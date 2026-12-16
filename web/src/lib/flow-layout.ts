import { MarkerType, Position, type Edge, type Node } from "@xyflow/react";
import type { FlowDsl, FlowEdgeDsl, FlowNodeDsl, RiskTier } from "@/types";

export type NodeCategory = "trigger" | "connector" | "transform" | "control";

export type FlowNodeData = {
  end?: boolean;
  category: NodeCategory;
  kind: string;
  label: string;
  description?: string;
  config: Record<string, unknown>;
  status?: "idle" | "success" | "failed" | "running" | "skipped";
  durationMs?: number;
};

export type StudioNode = Node<FlowNodeData, "flowNode">;
export type StudioEdge = Edge;

export const CARD_WIDTH = 160;
export const CARD_HEIGHT = 62;
export const TERMINAL_WIDTH = 76;
export const TERMINAL_HEIGHT = 34;
const GAP = 60;
const ROW = 148;

function width(node: StudioNode) {
  return node.data.category === "trigger" ? TERMINAL_WIDTH : CARD_WIDTH;
}

export const EDGE_STYLE = { strokeWidth: 1.5, stroke: "var(--flow-line)" };
export const EDGE_MARKER = {
  type: MarkerType.ArrowClosed,
  color: "var(--flow-line)",
  width: 14,
  height: 14,
};

// Longest-path ranks keep a join to the right of every incoming branch.
export function arrange(nodes: StudioNode[], edges: StudioEdge[]): StudioNode[] {
  const targetById = new Map(nodes.map((n) => [n.id, n]));
  const next = new Map(nodes.map((n) => [n.id, [] as string[]]));
  const pending = new Map(nodes.map((n) => [n.id, 0]));
  const rank = new Map(nodes.map((n) => [n.id, 0]));
  const handlers = new Map<string, string>();
  for (const { source, target } of edges) {
    if (!next.has(source) || !next.has(target)) continue;
    if (targetById.get(target)?.data.kind === "compensate") {
      handlers.set(target, source);
      continue;
    }
    next.get(source)!.push(target);
    pending.set(target, pending.get(target)! + 1);
  }
  const queue = nodes.filter((n) => pending.get(n.id) === 0 && !handlers.has(n.id)).map((n) => n.id);
  const columns = new Map<number, string[]>();
  for (const id of queue) {
    const col = rank.get(id)!;
    if (!columns.has(col)) columns.set(col, []);
    columns.get(col)!.push(id);
    for (const target of next.get(id)!) {
      rank.set(target, Math.max(rank.get(target)!, col + 1));
      pending.set(target, pending.get(target)! - 1);
      if (pending.get(target) === 0) queue.push(target);
    }
  }
  const unresolved = nodes.filter((n) => pending.get(n.id)! > 0 && !handlers.has(n.id));
  if (unresolved.length) columns.set(columns.size, unresolved.map((n) => n.id));
  const bypass = new Set<number>();
  for (const [id, outgoing] of next) {
    for (const target of outgoing) {
      for (let i = rank.get(id)! + 1; i < rank.get(target)!; i++) bypass.add(i);
    }
  }
  const positions = new Map<string, { x: number; y: number }>();
  const bottom = new Map<number, number>();
  let x = 0;
  for (const [col, ids] of columns) {
    const maxWidth = Math.max(...ids.map((id) => width(targetById.get(id)!)));
    ids.forEach((id, i) => {
      const lane = bypass.has(col)
        ? (i % 2 === 0 ? -1 : 1) * (Math.floor(i / 2) + 1)
        : i - (ids.length - 1) / 2;
      const y = lane * ROW;
      positions.set(id, { x, y });
      bottom.set(x, Math.max(bottom.get(x) ?? 0, y));
    });
    x += maxWidth + GAP;
  }
  for (const [id, parent] of handlers) {
    const colX = positions.get(parent)?.x ?? x;
    const y = (bottom.get(colX) ?? 0) + ROW;
    positions.set(id, { x: colX, y });
    bottom.set(colX, y);
  }
  return nodes.map((n) => ({ ...n, position: positions.get(n.id) ?? n.position }));
}

export function appendPosition(nodes: StudioNode[], selected: StudioNode | null) {
  if (!nodes.length) return { x: 0, y: 0 };
  const from = selected ?? nodes.reduce((a, b) => (a.position.x > b.position.x ? a : b));
  const x = from.position.x + width(from) + GAP;
  let y = from.position.y;
  while (nodes.some((n) => Math.abs(n.position.x - x) < CARD_WIDTH + 12 && Math.abs(n.position.y - y) < CARD_HEIGHT + 12)) y += ROW;
  return { x, y };
}

export function toStudioNodes(dsl: FlowDsl): StudioNode[] {
  const nodes = (dsl.nodes ?? []).map<StudioNode>((n, i) => ({
    id: n.id,
    type: "flowNode",
    position: n.position ?? { x: 40 + (i % 3) * 260, y: 40 + Math.floor(i / 3) * 150 },
    data: {
      category: (n.category ?? "transform") as NodeCategory,
      kind: n.kind,
      label: n.label || n.kind,
      description: n.description,
      config: (n.config ?? {}) as Record<string, unknown>,
      status: "idle",
    },
  }));
  return dsl.layout === "horizontal" ? nodes : arrange(nodes, toStudioEdges(dsl));
}

export function toStudioEdges(dsl: FlowDsl): StudioEdge[] {
  return (dsl.edges ?? []).map((e, i) => ({
    id: e.id ?? `e_${i}_${e.source}_${e.target}`,
    type: "smoothstep",
    source: e.source,
    target: e.target,
    ...(e.label ? { label: e.label } : {}),
    markerEnd: EDGE_MARKER,
    style: EDGE_STYLE,
  }));
}

export function toDsl(nodes: StudioNode[], edges: StudioEdge[], base: FlowDsl, dataSource?: Record<string, unknown>): FlowDsl {
  const cleanNodes: FlowNodeDsl[] = nodes
    .filter((n) => !n.data.end)
    .map((nd) => ({
      id: nd.id,
      category: nd.data.category,
      kind: nd.data.kind,
      label: nd.data.label,
      ...(nd.data.description ? { description: nd.data.description } : {}),
      config: nd.data.config ?? {},
      position: { x: Math.round(nd.position.x), y: Math.round(nd.position.y) },
    }));
  const cleanEdges: FlowEdgeDsl[] = edges
    .filter((e) => !String(e.id).startsWith("::end:") && !String(e.source).startsWith("::end:"))
    .map((e) => ({
      id: e.id,
      source: e.source,
      target: e.target,
      ...(typeof e.label === "string" && e.label ? { label: e.label } : {}),
    }));
  const out: FlowDsl = {
    ...base,
    layout: "horizontal",
    nodes: cleanNodes,
    edges: cleanEdges,
  };
  if (dataSource && Object.keys(dataSource).length > 0) out.dataSource = dataSource;
  else delete out.dataSource;
  return out;
}

export function defaultConfig(kind: string): Record<string, unknown> {
  switch (kind) {
    case "mcp_action":
      return {
        toolName: `act_${Math.random().toString(36).slice(2, 7)}`,
        dryRunSupported: true,
        inputSchema: { type: "object", properties: {}, required: [] },
      };
    case "schedule":
      return { cron: "0 2 * * *", timezone: "Asia/Shanghai" };
    case "http":
      return { method: "POST", path: "/v1/records", bodyJson: {} };
    case "soap":
      return { operation: "invoke" };
    case "postgres":
    case "mysql":
      return { sql: "SELECT 1" };
    case "doris":
      return { table: "dwd_table", batchSize: 5000 };
    case "im_bot":
      return { message: "写操作通知：{{input.requestId}}" };
    case "mapping":
      return { mappings: {} };
    case "xml_json":
      return { mode: "json_to_xml", rootTag: "Envelope" };
    case "schema_validate":
      return { schema: { type: "object", required: [], properties: {} } };
    case "script":
      return { expression: "input" };
    case "switch":
      return { expression: "true", trueLabel: "true", falseLabel: "false" };
    case "approval":
      return { message: "请确认本次写操作", timeoutSec: 43200 };
    case "compensate":
      return { note: "记录并通知失败补偿" };
    default:
      return {};
  }
}

export function makeNode(kind: string, label: string, category: NodeCategory, x: number, y: number): StudioNode {
  return {
    id: `${kind}_${Math.random().toString(36).slice(2, 7)}`,
    type: "flowNode",
    position: { x, y },
    data: {
      category,
      kind,
      label,
      config: defaultConfig(kind),
      status: "idle",
    },
  };
}

export function sampleInputFromSchema(flow: FlowDsl): Record<string, unknown> {
  for (const n of flow.nodes ?? []) {
    const schema = n.config?.inputSchema as Record<string, unknown> | undefined;
    if (n.kind === "mcp_action" && schema && typeof schema === "object") {
      const props = (schema.properties ?? {}) as Record<string, Record<string, unknown>>;
      const out: Record<string, unknown> = {};
      Object.entries(props).forEach(([k, v]) => {
        const def = v ?? {};
        if (def.type === "number" || def.type === "integer") out[k] = 1;
        else if (def.type === "boolean") out[k] = false;
        else if (def.type === "array") out[k] = [];
        else if (def.type === "object") out[k] = {};
        else out[k] = "sample";
      });
      return out;
    }
  }
  return {};
}

export function canvasGraph(nodes: StudioNode[], edges: StudioEdge[]) {
  const byId = new Map(nodes.map((n) => [n.id, n]));
  const continued = new Set<string>();
  const graphNodes: StudioNode[] = [...nodes];
  const graphEdges: StudioEdge[] = edges.map((edge) => {
    const from = byId.get(edge.source);
    const to = byId.get(edge.target);
    if (!from || !to) return edge;
    const handler = to.data.kind === "compensate";
    if (!handler) continued.add(from.id);
    const dx = to.position.x - from.position.x;
    const dy = to.position.y - from.position.y;
    let sourceHandle = "right", targetHandle = "left";
    if (Math.abs(dy) > CARD_HEIGHT) {
      if (Math.abs(dx) < CARD_WIDTH || from.data.kind === "switch") sourceHandle = dy > 0 ? "down" : "up";
      if (Math.abs(dx) < CARD_WIDTH || sourceHandle === "right") targetHandle = dy > 0 ? "top" : "bottom";
    }
    return { ...edge, sourceHandle, targetHandle };
  });
  for (const n of nodes) {
    if (continued.has(n.id) || n.data.kind === "compensate" || n.data.end) continue;
    let id = "::end:" + n.id;
    while (byId.has(id)) id += ":";
    const x = n.position.x + width(n) + GAP;
    const y = n.position.y;
    if (nodes.some((other) => Math.abs(other.position.y - y) < CARD_HEIGHT && other.position.x < x + TERMINAL_WIDTH + 8
      && other.position.x + width(other) > x - GAP + 8)) continue;
    graphNodes.push({
      id,
      type: "flowNode",
      position: { x, y },
      data: { category: "control", kind: "end", label: "结束", config: {}, end: true },
      draggable: false,
      selectable: false,
      deletable: false,
      connectable: false,
      focusable: false,
      width: TERMINAL_WIDTH,
      height: TERMINAL_HEIGHT,
      handles: [{ type: "target", id: "left", position: Position.Left, x: 0, y: TERMINAL_HEIGHT / 2 - 1, height: 2 }],
    });
    graphEdges.push({
      id,
      source: n.id,
      sourceHandle: "right",
      target: id,
      targetHandle: "left",
      selectable: false,
      deletable: false,
      focusable: false,
      markerEnd: EDGE_MARKER,
      style: EDGE_STYLE,
    });
  }
  return { nodes: graphNodes, edges: graphEdges };
}

export const KIND_META: Record<string, { label: string; category: NodeCategory }> = {
  mcp_action: { label: "MCP 入口", category: "trigger" },
  webhook: { label: "MCP 入口", category: "trigger" },
  schedule: { label: "定时调度", category: "trigger" },
  http: { label: "HTTP 接口", category: "connector" },
  soap: { label: "SOAP / WebService", category: "connector" },
  postgres: { label: "PostgreSQL", category: "connector" },
  mysql: { label: "MySQL", category: "connector" },
  doris: { label: "Apache Doris", category: "connector" },
  im_bot: { label: "消息通知", category: "connector" },
  mapping: { label: "字段映射模板", category: "transform" },
  xml_json: { label: "XML ↔ JSON", category: "transform" },
  schema_validate: { label: "输入结构校验", category: "transform" },
  script: { label: "受限表达式", category: "transform" },
  switch: { label: "条件路由", category: "control" },
  approval: { label: "写操作人工审批", category: "control" },
  compensate: { label: "失败补偿", category: "control" },
};

export const PALETTE_GROUPS: { title: string; kinds: { kind: string; label: string; category: NodeCategory }[] }[] = [
  { title: "入口触发", kinds: [{ kind: "mcp_action", label: "MCP 入口", category: "trigger" }, { kind: "schedule", label: "定时调度", category: "trigger" }] },
  {
    title: "系统连接",
    kinds: [
      { kind: "http", label: "HTTP 接口", category: "connector" },
      { kind: "soap", label: "SOAP / WebService", category: "connector" },
      { kind: "im_bot", label: "消息通知", category: "connector" },
      { kind: "postgres", label: "PostgreSQL", category: "connector" },
      { kind: "mysql", label: "MySQL", category: "connector" },
      { kind: "doris", label: "Apache Doris", category: "connector" },
    ],
  },
  {
    title: "映射与转换",
    kinds: [
      { kind: "mapping", label: "字段映射模板", category: "transform" },
      { kind: "xml_json", label: "XML ↔ JSON", category: "transform" },
      { kind: "schema_validate", label: "输入结构校验", category: "transform" },
      { kind: "script", label: "受限表达式", category: "transform" },
      { kind: "switch", label: "条件路由", category: "control" },
    ],
  },
  { title: "控制与补偿", kinds: [{ kind: "approval", label: "写操作人工审批", category: "control" }, { kind: "compensate", label: "失败补偿", category: "control" }] },
];

export const RISK_OPTIONS: { value: RiskTier; label: string }[] = [
  { value: "safe_write", label: "低风险写入" },
  { value: "guarded_write", label: "条件审批" },
  { value: "high_risk", label: "强制审批" },
];
