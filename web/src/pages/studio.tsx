import { useCallback, useEffect, useMemo, useReducer, useRef, useState, type DragEvent as ReactDragEvent } from "react";
import {
  Background,
  BackgroundVariant,
  Controls,
  ReactFlow,
  addEdge,
  type Connection as XYConnection,
  type EdgeChangeset,
  type EdgeMouseHandler,
  type NodeChangeset,
  type ReactFlowInstance,
  type NodeMouseHandler,
} from "@xyflow/react";
import {
  ArrowLeft,
  Braces,
  ChevronDown,
  ChevronRight,
  FlaskConical,
  GripVertical,
  LayoutPanelLeft,
  Loader2,
  LockKeyhole,
  Network,
  PanelRight,
  Play,
  Redo2,
  Save,
  Trash2,
  Undo2,
  Workflow,
  X,
} from "lucide-react";
import { toast } from "sonner";
import { PageContainer, LoadingBlock, EmptyState, Field, JsonBlock, StatusBadge } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { nodeIcon, studioNodeTypes } from "@/components/flow-node-card";
import { api } from "@/lib/api";
import { formatDate, formatDuration } from "@/lib/format";
import {
  createFlowHistory,
  flowHistoryReducer,
  type FlowDocument,
} from "@/lib/flow-history";
import { useRouter } from "@/lib/router";
import {
  CARD_HEIGHT,
  CARD_WIDTH,
  EDGE_MARKER,
  EDGE_STYLE,
  RISK_OPTIONS,
  TERMINAL_HEIGHT,
  TERMINAL_WIDTH,
  appendPosition,
  arrange,
  canvasGraph,
  findEdgeNearPoint,
  makeNode,
  sampleInputFromSchema,
  toDsl,
  toStudioEdges,
  toStudioNodes,
  type FlowNodeData,
  type NodeCategory,
  type StudioEdge,
  type StudioNode,
} from "@/lib/flow-layout";
import type {
  ConnectionRecord,
  ExecutionRecord,
  FlowRecord,
  NodeCatalog,
  NodeCatalogItem,
  RiskTier,
} from "@/types";

const NODE_DRAG_TYPE = "application/x-provid-node-kind";
const EDGE_DROP_THRESHOLD = 32;
const ERROR_EDGE_LABEL = /(异常|失败|补偿|error|fail)/i;
const PALETTE_SECTIONS: { key: string; title: string; kinds: string[]; defaultOpen: boolean }[] = [
  {
    key: "entry",
    title: "入口触发",
    defaultOpen: true,
    kinds: ["mcp_action", "webhook", "schedule"],
  },
  {
    key: "common-connectors",
    title: "常用连接与写入",
    defaultOpen: true,
    kinds: ["http", "data_query", "postgres", "mysql", "doris", "jdbc_write", "sql_execute", "im_bot", "email_send"],
  },
  {
    key: "common-flow",
    title: "常用转换与控制",
    defaultOpen: true,
    kinds: ["mapping", "template_render", "switch", "approval", "sub_process"],
  },
  {
    key: "more-transform",
    title: "更多转换",
    defaultOpen: false,
    kinds: [
      "field_value_map", "data_filter", "data_transform", "response_crop", "return_data",
      "data_merge", "data_split", "variable_set", "schema_validate", "xml_json", "script",
    ],
  },
  {
    key: "file-transfer",
    title: "文件传输",
    defaultOpen: false,
    kinds: ["file_download", "file_upload", "sftp_read", "sftp_write", "ftp_read", "ftp_write"],
  },
  {
    key: "messaging",
    title: "消息队列",
    defaultOpen: false,
    kinds: ["kafka_send", "rabbitmq_send", "rocketmq_send", "mqtt_send", "jms_send"],
  },
  {
    key: "protocols",
    title: "外部协议与扩展",
    defaultOpen: false,
    kinds: ["soap", "tcp", "dubbo"],
  },
  {
    key: "async",
    title: "异步与延时",
    defaultOpen: false,
    kinds: ["async_queue", "async_callback", "delay"],
  },
  {
    key: "debug",
    title: "调试与说明",
    defaultOpen: false,
    kinds: ["note", "mock_response", "debug_log"],
  },
  {
    key: "reliability",
    title: "可靠性",
    defaultOpen: false,
    kinds: ["compensate"],
  },
];

const edgeDefaults = {
  type: "smoothstep",
  markerEnd: EDGE_MARKER,
  style: EDGE_STYLE,
  labelStyle: { fill: "var(--muted-foreground)", fontSize: 11, fontWeight: 500 },
  labelBgStyle: { fill: "var(--canvas-bg)" },
  labelBgPadding: [5, 2] as [number, number],
  labelBgBorderRadius: 4,
};

function parseObject(text: string): { ok: true; value: Record<string, unknown> | undefined } | { ok: false } {
  if (!text.trim()) return { ok: true, value: undefined };
  try {
    const parsed = JSON.parse(text);
    if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) return { ok: false };
    return { ok: true, value: parsed as Record<string, unknown> };
  } catch {
    return { ok: false };
  }
}

export function StudioPage({ flowId, onChanged }: { flowId?: string; onChanged: () => void }) {
  const { navigate } = useRouter();
  const [flow, setFlow] = useState<FlowRecord | null>(null);
  const [connections, setConnections] = useState<ConnectionRecord[]>([]);
  const [catalog, setCatalog] = useState<NodeCatalog | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");

  useEffect(() => {
    if (!flowId) {
      setError("缺少流程 ID");
      setLoading(false);
      return;
    }
    let alive = true;
    void (async () => {
      try {
        const [f, c, cat] = await Promise.all([
          api<FlowRecord>(`/api/action/flows/${encodeURIComponent(flowId)}`),
          api<ConnectionRecord[]>("/api/action/connections").catch(() => [] as ConnectionRecord[]),
          api<NodeCatalog>("/api/action/node-catalog"),
        ]);
        if (!alive) return;
        setFlow(f);
        setConnections(c);
        setCatalog(cat);
      } catch (err) {
        if (alive) setError(err instanceof Error ? err.message : "加载流程失败");
      } finally {
        if (alive) setLoading(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [flowId]);

  if (loading) return <PageContainer><LoadingBlock label="正在加载流程编辑器…" /></PageContainer>;
  if (error || !flow || !catalog) {
    return (
      <PageContainer>
        <EmptyState
          icon={Workflow}
          title="找不到这条流程"
          description={error || "它可能已被删除，或链接中的 ID 不存在。"}
          action={<Button size="sm" onClick={() => navigate("/flows")}>返回流程</Button>}
        />
      </PageContainer>
    );
  }
  return <StudioWorkspace key={flow.id} flow={flow} connections={connections} catalog={catalog} onFlowUpdated={setFlow} onChanged={onChanged} />;
}

function StudioWorkspace({
  flow,
  connections,
  catalog,
  onFlowUpdated,
  onChanged,
}: {
  flow: FlowRecord;
  connections: ConnectionRecord[];
  catalog: NodeCatalog;
  onFlowUpdated: (flow: FlowRecord) => void;
  onChanged: () => void;
}) {
  const initialDocument = useMemo<FlowDocument>(() => ({
    nodes: toStudioNodes(flow.dsl, catalog),
    edges: toStudioEdges(flow.dsl),
    dataSourceText: flow.dsl.dataSource ? JSON.stringify(flow.dsl.dataSource, null, 2) : "",
  }), [flow.dsl, catalog]);
  const [history, dispatchHistory] = useReducer(flowHistoryReducer, initialDocument, createFlowHistory);
  const { nodes, edges, dataSourceText } = history.doc;
  const dirty = history.currentKey !== history.savedKey;
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [selectedEdgeId, setSelectedEdgeId] = useState<string | null>(null);
  const [paletteOpen, setPaletteOpen] = useState(true);
  const [inspectorOpen, setInspectorOpen] = useState(false);
  const [inspectorTab, setInspectorTab] = useState("node");
  const [saving, setSaving] = useState(false);
  const [running, setRunning] = useState(false);
  const [execResult, setExecResult] = useState<ExecutionRecord | null>(null);
  const [stepStatus, setStepStatus] = useState<Record<string, { status: NonNullable<FlowNodeData["status"]>; durationMs?: number }>>({});
  const [runInputText, setRunInputText] = useState(() => JSON.stringify(sampleInputFromSchema(flow.dsl), null, 2));
  const [configText, setConfigText] = useState("");
  const [configError, setConfigError] = useState("");
  const [draggingKind, setDraggingKind] = useState<string | null>(null);
  const [dropHover, setDropHover] = useState(false);
  const [openGroups, setOpenGroups] = useState<Set<string>>(() =>
    new Set(PALETTE_SECTIONS.filter((section) => section.defaultOpen).map((section) => section.key)),
  );
  const [mcpEnabled, setMcpEnabled] = useState(flow.mcpEnabled);
  const [riskTier, setRiskTier] = useState<RiskTier>(flow.riskTier);
  const [dryRunSupported, setDryRunSupported] = useState(flow.dryRunSupported);
  const [toolName, setToolName] = useState(flow.toolName);
  const [idempotencyKeyExpr, setIdempotencyKeyExpr] = useState(flow.idempotencyKeyExpr);
  const [patchDescription, setPatchDescription] = useState(flow.dsl.description ?? flow.description ?? "");
  const [patching, setPatching] = useState(false);
  const rfRef = useRef<ReactFlowInstance<StudioNode, StudioEdge> | null>(null);
  const undoRef = useRef<() => void>(() => {});

  const nodesWithStatus = useMemo(() => nodes.map((node) => {
    const runtime = stepStatus[node.id];
    return {
      ...node,
      data: {
        ...node.data,
        ...(runtime ?? { status: "idle" as const, durationMs: undefined }),
      },
    };
  }), [nodes, stepStatus]);
  const display = useMemo(() => {
    const graph = canvasGraph(nodesWithStatus, edges);
    return {
      nodes: graph.nodes.map((node) => (node.data.end ? node : { ...node, selected: node.id === selectedId })),
      edges: graph.edges.map((edge) => (
        String(edge.id).startsWith("::end:") ? edge : { ...edge, selected: edge.id === selectedEdgeId }
      )),
    };
  }, [nodesWithStatus, edges, selectedId, selectedEdgeId]);
  const selectedNode = useMemo(() => nodes.find((n) => n.id === selectedId) ?? null, [nodes, selectedId]);
  const selectedEdge = useMemo(() => edges.find((e) => e.id === selectedEdgeId) ?? null, [edges, selectedEdgeId]);
  const selectedEdgeSource = selectedEdge ? nodes.find((n) => n.id === selectedEdge.source) ?? null : null;
  const selectedEdgeTarget = selectedEdge ? nodes.find((n) => n.id === selectedEdge.target) ?? null : null;
  const selectedEdgeLabel = typeof selectedEdge?.label === "string" ? selectedEdge.label : "";
  const switchTrueLabel = selectedEdgeSource?.data.kind === "switch"
    ? String(selectedEdgeSource.data.config?.trueLabel ?? "true") : "";
  const switchFalseLabel = selectedEdgeSource?.data.kind === "switch"
    ? String(selectedEdgeSource.data.config?.falseLabel ?? "false") : "";
  const connectionName = useMemo(() => new Map(connections.map((c) => [c.id, c.name])), [connections]);
  const catalogByKind = useMemo(() => new Map(catalog.nodes.map((n) => [n.kind, n])), [catalog]);
  const selectedItem = selectedNode ? catalogByKind.get(selectedNode.data.kind) : undefined;
  const paletteGroups = useMemo(() => {
    const used = new Set<string>();
    const groups = PALETTE_SECTIONS.map((section) => {
      const items: NodeCatalogItem[] = [];
      for (const kind of section.kinds) {
        const item = catalogByKind.get(kind);
        if (!item || used.has(item.kind)) continue;
        used.add(item.kind);
        items.push(item);
      }
      return { key: section.key, title: section.title, defaultOpen: section.defaultOpen, items };
    }).filter((group) => group.items.length > 0);
    const rest = catalog.nodes.filter((item) => !used.has(item.kind));
    if (rest.length) groups.push({ key: "other", title: "其他节点", defaultOpen: false, items: rest });
    return groups;
  }, [catalog, catalogByKind]);
  const toggleGroup = useCallback((key: string) => {
    setOpenGroups((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  }, []);
  const schemaEntries = useMemo(() => {
    const props = selectedItem?.configSchema?.properties ?? {};
    return Object.entries(props).filter(([, def]) =>
      ["string", "number", "integer", "boolean"].includes(String(def.type ?? "string")),
    );
  }, [selectedItem]);

  useEffect(() => {
    if (!selectedNode) {
      setConfigText("");
      setConfigError("");
      return;
    }
    setConfigText(JSON.stringify(selectedNode.data.config ?? {}, null, 2));
    setConfigError("");
  }, [selectedId]);

  useEffect(() => {
    if (selectedId && !selectedNode) {
      setSelectedId(null);
      setConfigText("");
      setConfigError("");
    }
  }, [selectedId, selectedNode]);

  useEffect(() => {
    if (selectedEdgeId && !edges.some((edge) => edge.id === selectedEdgeId)) {
      setSelectedEdgeId(null);
      if (inspectorTab === "edge") setInspectorTab("node");
    }
  }, [edges, inspectorTab, selectedEdgeId]);

  const dataSourceParse = useMemo(() => parseObject(dataSourceText), [dataSourceText]);
  const dataSourceInvalid = !dataSourceParse.ok;
  const activeDataSource = dataSourceParse.ok
    ? dataSourceParse.value
    : (dataSourceText.trim() ? flow.dsl.dataSource : undefined);

  const fit = useCallback(() => {
    window.requestAnimationFrame(() => rfRef.current?.fitView({ padding: 0.2, maxZoom: 1 }));
  }, []);

  const handleNodesChange = useCallback((changes: NodeChangeset<StudioNode>) => {
    dispatchHistory({ type: "nodeChanges", changes: changes.toArray() });
  }, []);

  const handleEdgesChange = useCallback((changes: EdgeChangeset<StudioEdge>) => {
    dispatchHistory({ type: "edgeChanges", changes: changes.toArray() });
  }, []);

  const onNodeDragStop = useCallback(() => {
    window.requestAnimationFrame(() => dispatchHistory({ type: "commitCurrent", label: "移动节点" }));
  }, []);

  const onConnect = (connection: XYConnection) => {
    const nextEdges = addEdge({
      ...connection,
      id: `e_${crypto.randomUUID().slice(0, 8)}`,
      type: "smoothstep",
      markerEnd: EDGE_MARKER,
      style: EDGE_STYLE,
    }, edges);
    dispatchHistory({
      type: "commit",
      doc: { nodes, edges: nextEdges, dataSourceText },
      label: "连接节点",
    });
  };

  const onNodeClick: NodeMouseHandler<StudioNode> = (_, node) => {
    if (node.data.end) return;
    setSelectedId(node.id);
    setSelectedEdgeId(null);
    setInspectorOpen(true);
    setInspectorTab("node");
  };

  const onEdgeClick: EdgeMouseHandler<StudioEdge> = (_, edge) => {
    if (String(edge.id).startsWith("::end:")) return;
    setSelectedEdgeId(edge.id);
    setSelectedId(null);
    setInspectorOpen(true);
    setInspectorTab("edge");
  };

  const onPaneClick = () => {
    setSelectedId(null);
    setSelectedEdgeId(null);
  };

  const updateNode = (id: string, patch: Partial<FlowNodeData>, meta?: { label?: string; coalesceKey?: string }) => {
    const nextNodes = nodes.map((node) => (
      node.id === id ? { ...node, data: { ...node.data, ...patch } } : node
    ));
    dispatchHistory({
      type: "commit",
      doc: { nodes: nextNodes, edges, dataSourceText },
      label: meta?.label ?? "编辑节点",
      coalesceKey: meta?.coalesceKey,
    });
  };

  const updateEdgeLabel = (edgeId: string, label: string) => {
    const nextEdges = edges.map((edge) => {
      if (edge.id !== edgeId) return edge;
      const copy = { ...edge };
      if (label) copy.label = label;
      else delete copy.label;
      return copy;
    });
    dispatchHistory({
      type: "commit",
      doc: { nodes, edges: nextEdges, dataSourceText },
      label: "编辑连线标签",
      coalesceKey: `edge:${edgeId}:label`,
    });
  };

  const updateDataSourceText = (text: string) => {
    dispatchHistory({
      type: "commit",
      doc: { nodes, edges, dataSourceText: text },
      label: "编辑来源核验配置",
      coalesceKey: "flow:dataSource",
    });
  };

  const onConfigChange = (text: string) => {
    setConfigText(text);
    if (!selectedNode) return;
    try {
      const parsed = JSON.parse(text || "{}");
      if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) throw new Error("配置必须是 JSON 对象");
      setConfigError("");
      updateNode(selectedNode.id, { config: parsed as Record<string, unknown> }, {
        label: "编辑节点配置",
        coalesceKey: `node:${selectedNode.id}:config`,
      });
    } catch (err) {
      setConfigError(err instanceof Error ? err.message : "配置不是合法 JSON 对象");
    }
  };

  const updateConfigField = (key: string, value: unknown) => {
    if (!selectedNode) return;
    const next = { ...(selectedNode.data.config ?? {}) };
    if (value === undefined) delete next[key];
    else next[key] = value;
    updateNode(selectedNode.id, { config: next }, {
      label: "编辑节点配置",
      coalesceKey: `node:${selectedNode.id}:field:${key}`,
    });
    setConfigText(JSON.stringify(next, null, 2));
    setConfigError("");
  };

  const onCanvasDragOver = useCallback((e: ReactDragEvent<HTMLDivElement>) => {
    if (!Array.from(e.dataTransfer.types).includes(NODE_DRAG_TYPE)) return;
    e.preventDefault();
    e.dataTransfer.dropEffect = "copy";
    setDropHover(true);
  }, []);

  const onCanvasDragLeave = useCallback((e: ReactDragEvent<HTMLDivElement>) => {
    if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setDropHover(false);
  }, []);

  const onCanvasDrop = (e: ReactDragEvent<HTMLDivElement>) => {
    const kind = e.dataTransfer.getData(NODE_DRAG_TYPE) || e.dataTransfer.getData("text/plain");
    const item = catalogByKind.get(kind);
    setDropHover(false);
    setDraggingKind(null);
    if (!item) return;
    e.preventDefault();
    if (!item.available) {
      toast.error("该节点依赖连接器插件，当前未安装，无法使用");
      return;
    }
    const category = (item.category ?? "transform") as NodeCategory;
    const width = category === "trigger" ? TERMINAL_WIDTH : CARD_WIDTH;
    const height = category === "trigger" ? TERMINAL_HEIGHT : CARD_HEIGHT;
    let point: { x: number; y: number };
    if (rfRef.current) {
      point = rfRef.current.screenToFlowPosition({ x: e.clientX, y: e.clientY });
    } else {
      point = appendPosition(nodes, selectedNode);
    }
    const node = makeNode(item, point.x - width / 2, point.y - height / 2);
    const canInline = category !== "trigger" && item.kind !== "compensate";
    const hit = canInline ? findEdgeNearPoint(nodes, edges, point, EDGE_DROP_THRESHOLD) : null;
    let inserted = false;
    let nextEdges = edges;
    if (hit) {
      const original = hit.edge;
      const targetNode = nodes.find((n) => n.id === original.target);
      const label = typeof original.label === "string" ? original.label : "";
      const splittable = targetNode && targetNode.data.kind !== "compensate" && !ERROR_EDGE_LABEL.test(label);
      if (splittable) {
        const first: StudioEdge = {
          id: `e_${crypto.randomUUID().slice(0, 8)}`,
          type: "smoothstep",
          source: original.source,
          target: node.id,
          ...(label ? { label } : {}),
          markerEnd: EDGE_MARKER,
          style: EDGE_STYLE,
        };
        const second: StudioEdge = {
          id: `e_${crypto.randomUUID().slice(0, 8)}`,
          type: "smoothstep",
          source: node.id,
          target: original.target,
          markerEnd: EDGE_MARKER,
          style: EDGE_STYLE,
        };
        nextEdges = [...edges.filter((edge) => edge.id !== original.id), first, second];
        inserted = true;
      }
    }
    const nextNodes = [...nodes, node];
    dispatchHistory({
      type: "commit",
      doc: { nodes: nextNodes, edges: nextEdges, dataSourceText },
      label: inserted ? `插入「${item.title}」到连线` : `添加节点「${item.title}」`,
    });
    setSelectedId(node.id);
    setSelectedEdgeId(null);
    setInspectorOpen(true);
    setInspectorTab("node");
    if (inserted) toast.success(`已将「${item.title}」插入连线并连接两端`);
  };

  const deleteNode = () => {
    if (!selectedNode) return;
    const label = selectedNode.data.label;
    const nextNodes = nodes.filter((node) => node.id !== selectedNode.id);
    const nextEdges = edges.filter((edge) => edge.source !== selectedNode.id && edge.target !== selectedNode.id);
    dispatchHistory({
      type: "commit",
      doc: { nodes: nextNodes, edges: nextEdges, dataSourceText },
      label: `删除节点「${label}」`,
    });
    setSelectedId(null);
    setSelectedEdgeId(null);
    setConfigText("");
    setConfigError("");
    toast(`已删除节点「${label}」`, {
      description: "可使用撤销按钮或 Ctrl/⌘+Z 恢复",
      action: { label: "撤销", onClick: () => undoRef.current() },
    });
  };

  const deleteEdge = (edgeId: string) => {
    const edge = edges.find((item) => item.id === edgeId);
    if (!edge) return;
    dispatchHistory({
      type: "commit",
      doc: { nodes, edges: edges.filter((item) => item.id !== edgeId), dataSourceText },
      label: "删除连线",
    });
    setSelectedEdgeId(null);
    if (inspectorTab === "edge") setInspectorTab("node");
    toast("已删除连线", {
      description: "可使用撤销按钮或 Ctrl/⌘+Z 恢复",
      action: { label: "撤销", onClick: () => undoRef.current() },
    });
  };

  const arrangeCanvas = () => {
    const nextNodes = arrange(nodes, edges);
    dispatchHistory({
      type: "commit",
      doc: { nodes: nextNodes, edges, dataSourceText },
      label: "横向整理",
    });
    window.setTimeout(fit, 30);
  };

  const canUndo = history.index > 0;
  const canRedo = history.index < history.entries.length - 1;
  const undoLabel = canUndo ? history.entries[history.index].label : "";
  const redoLabel = canRedo ? history.entries[history.index + 1].label : "";

  const applyHistoryStep = useCallback((direction: "undo" | "redo") => {
    if (saving) return;
    const targetIndex = direction === "undo" ? history.index - 1 : history.index + 1;
    if (targetIndex < 0 || targetIndex >= history.entries.length) return;
    const target = history.entries[targetIndex];
    dispatchHistory({ type: direction });
    setConfigError("");
    if (selectedId) {
      const restored = target.doc.nodes.find((node) => node.id === selectedId);
      if (!restored) {
        setSelectedId(null);
        setConfigText("");
      } else {
        setConfigText(JSON.stringify(restored.data.config ?? {}, null, 2));
      }
    }
    if (selectedEdgeId && !target.doc.edges.some((edge) => edge.id === selectedEdgeId)) {
      setSelectedEdgeId(null);
      if (inspectorTab === "edge") setInspectorTab("node");
    }
  }, [dispatchHistory, history, inspectorTab, saving, selectedEdgeId, selectedId]);
  const undo = useCallback(() => applyHistoryStep("undo"), [applyHistoryStep]);
  const redo = useCallback(() => applyHistoryStep("redo"), [applyHistoryStep]);
  undoRef.current = undo;

  useEffect(() => {
    const isTextEditing = (target: EventTarget | null) => {
      const el = target instanceof Element ? target : null;
      return Boolean(el?.closest("input, textarea, select, [contenteditable='true'], [role='textbox'], [role='combobox'], [role='menuitem']"));
    };
    const handleKeyDown = (event: KeyboardEvent) => {
      const key = event.key.toLowerCase();
      if ((event.metaKey || event.ctrlKey) && !event.altKey && !event.isComposing) {
        if (isTextEditing(event.target)) return;
        if (key === "z") {
          event.preventDefault();
          if (saving) return;
          if (event.shiftKey) redo();
          else undo();
          return;
        }
        if (key === "y" && !event.shiftKey) {
          event.preventDefault();
          if (saving) return;
          redo();
          return;
        }
      }
      if (event.key === "Backspace" || event.key === "Delete") {
        const el = event.target instanceof Element ? event.target : null;
        if (el?.closest("input, textarea, select, [contenteditable='true'], [role='textbox'], [role='combobox'], [role='menuitem'], button, a, [role='button'], [role='tab'], [role='dialog']")) return;
        if (selectedId) {
          event.preventDefault();
          deleteNode();
        } else if (selectedEdgeId) {
          event.preventDefault();
          deleteEdge(selectedEdgeId);
        }
      }
    };
    window.addEventListener("keydown", handleKeyDown);
    return () => window.removeEventListener("keydown", handleKeyDown);
  });

  async function save(status: "DRAFT" | "PUBLISHED") {
    if (saving) return;
    if (dataSourceInvalid || configError) {
      toast.error("请先修正 JSON 配置错误");
      return;
    }
    const keyAtSave = history.currentKey;
    setSaving(true);
    try {
      const dsl = toDsl(nodes, edges, flow.dsl, dataSourceParse.ok ? dataSourceParse.value : undefined);
      const updated = await api<FlowRecord>(`/api/action/flows/${flow.id}`, {
        method: "PUT",
        body: { dsl, status },
      });
      onFlowUpdated(updated);
      dispatchHistory({ type: "markSaved", key: keyAtSave });
      toast.success(status === "PUBLISHED" ? "流程已校验并发布" : "已保存为草稿，对外调用已关闭");
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "保存失败");
    } finally {
      setSaving(false);
    }
  }

  async function patchMcp() {
    if (patching) return;
    setPatching(true);
    try {
      const updated = await api<FlowRecord>(`/api/action/flows/${flow.id}/mcp`, {
        method: "PATCH",
        body: {
          enabled: mcpEnabled,
          riskTier,
          dryRunSupported,
          toolName: toolName.trim(),
          idempotencyKeyExpr: idempotencyKeyExpr.trim(),
          description: patchDescription.trim(),
        },
      });
      onFlowUpdated(updated);
      toast.success("MCP 设置已保存为草稿，需重新发布后生效");
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "更新 MCP 设置失败");
    } finally {
      setPatching(false);
    }
  }

  async function runFlow(dryRun: boolean) {
    if (running) return;
    if (dirty) {
      toast.info("请先保存变更，再运行或预演流程");
      return;
    }
    if (!dryRun && flow.status !== "PUBLISHED") {
      toast.info("正式运行前需要先发布流程");
      return;
    }
    let input: Record<string, unknown>;
    try {
      const parsed = JSON.parse(runInputText || "{}");
      if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) throw new Error("试运行输入必须是 JSON 对象");
      input = parsed as Record<string, unknown>;
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "试运行输入不是合法 JSON 对象");
      return;
    }
    setRunning(true);
    setStepStatus({});
    try {
      const res = await api<ExecutionRecord>(`/api/action/flows/${flow.id}/run`, {
        method: "POST",
        body: { dryRun, input },
      });
      setExecResult(res);
      const nextStatuses: Record<string, { status: NonNullable<FlowNodeData["status"]>; durationMs?: number }> = {};
      for (const step of res.steps ?? []) {
        nextStatuses[step.nodeId] = { status: step.status, durationMs: step.durationMs };
      }
      setStepStatus(nextStatuses);
      setInspectorOpen(true);
      setInspectorTab("run");
      if (res.status === "SUCCESS") {
        toast.success(dryRun ? (res.approvalRequired ? "预演完成：正式执行需人工审批" : "预演通过") : "流程执行成功");
      } else if (res.status === "WAITING_APPROVAL") {
        toast.info(`已挂起等待人工审批，审批单 ${res.approvalId ?? ""}`);
      } else if (res.status === "WAITING_CALLBACK") {
        toast.info("已挂起等待外部回调，回调令牌仅展示一次");
      } else {
        toast.error(`执行结果：${res.status}${res.error ? " · " + res.error : ""}`);
      }
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "运行失败");
    } finally {
      setRunning(false);
    }
  }

  const selectedOutput = selectedId ? execResult?.steps?.find((s) => s.nodeId === selectedId)?.output : undefined;

  return (
    <div className="flex h-[calc(100dvh-56px)] min-h-[520px] w-full flex-col bg-background">
      <div className="flex h-12 shrink-0 flex-wrap items-center gap-2 border-b border-border bg-card px-3">
        <Button variant="ghost" size="icon-sm" asChild title="返回流程列表">
          <a href="#/flows" aria-label="返回流程列表"><ArrowLeft className="size-4" /></a>
        </Button>
        <div className="flex min-w-0 items-center gap-2">
          <h2 className="max-w-56 truncate text-sm font-semibold" title={flow.name}>{flow.name}</h2>
          <StatusBadge value={flow.status} />
          {dirty ? <span className="hidden text-[10px] text-[var(--warning)] sm:inline">有未保存变更</span> : null}
        </div>
        <div className="ml-auto flex flex-wrap items-center gap-1.5">
          <Button
            variant="outline"
            size="icon-sm"
            data-action="undo"
            disabled={!canUndo || saving}
            onClick={undo}
            aria-label="撤销"
            title={canUndo ? `撤销：${undoLabel}（Ctrl/⌘+Z）` : "暂无可撤销操作（Ctrl/⌘+Z）"}
          >
            <Undo2 className="size-3.5" />
          </Button>
          <Button
            variant="outline"
            size="icon-sm"
            data-action="redo"
            disabled={!canRedo || saving}
            onClick={redo}
            aria-label="重做"
            title={canRedo ? `重做：${redoLabel}（Ctrl/⌘+Shift+Z 或 Ctrl+Y）` : "暂无可重做操作（Ctrl/⌘+Shift+Z 或 Ctrl+Y）"}
          >
            <Redo2 className="size-3.5" />
          </Button>
          <span className="mx-0.5 hidden h-5 w-px bg-border sm:block" aria-hidden="true" />
          <Button variant="outline" size="sm" onClick={() => setPaletteOpen((v) => !v)}>
            <LayoutPanelLeft className="size-3.5" /> 节点库
          </Button>
          <Button variant="outline" size="sm" onClick={arrangeCanvas}>
            <Network className="size-3.5" /> 横向整理
          </Button>
          <Button variant="outline" size="sm" onClick={() => setInspectorOpen((v) => !v)}>
            <PanelRight className="size-3.5" /> 配置面板
          </Button>
          <Button variant="outline" size="sm" disabled={saving} onClick={() => void save("DRAFT")}>
            <Save className="size-3.5" /> {saving ? "保存中…" : flow.status === "PUBLISHED" ? "撤回并保存" : "保存草稿"}
          </Button>
          <Button size="sm" disabled={saving} onClick={() => void save("PUBLISHED")}>
            <Play className="size-3.5" /> 校验并发布
          </Button>
        </div>
      </div>
      <div className="relative flex min-h-0 flex-1">
        {paletteOpen ? (
          <aside className="absolute inset-y-0 left-0 z-20 flex w-60 flex-col border-r border-border bg-card shadow-xl lg:static lg:shadow-none">
            <div className="flex h-10 items-center justify-between border-b border-border px-3">
              <span className="text-xs font-semibold">节点库 <span className="ml-1 font-normal text-muted-foreground">{catalog.nodes.length}</span></span>
              <button type="button" className="rounded p-1 text-muted-foreground hover:bg-secondary" onClick={() => setPaletteOpen(false)} aria-label="关闭节点库">
                <X className="size-3.5" />
              </button>
            </div>
            <div className="flex-1 space-y-1.5 overflow-y-auto p-2.5">
              {paletteGroups.map((group, groupIndex) => {
                const open = openGroups.has(group.key);
                const previousDefaultOpen = groupIndex > 0 ? paletteGroups[groupIndex - 1].defaultOpen : true;
                return (
                  <div key={group.key}>
                    {!group.defaultOpen && previousDefaultOpen ? (
                      <div className="mb-1 mt-2 flex items-center gap-2 px-1 text-[9px] font-medium tracking-wide text-muted-foreground/70">
                        <span className="h-px flex-1 bg-border" />
                        更多节点
                        <span className="h-px flex-1 bg-border" />
                      </div>
                    ) : null}
                    <button
                      type="button"
                      data-palette-group={group.key}
                      data-open={open ? "true" : "false"}
                      aria-expanded={open}
                      onClick={() => toggleGroup(group.key)}
                      className="flex w-full items-center justify-between gap-2 rounded px-1 py-1 text-left text-[10px] font-medium text-muted-foreground transition-colors hover:bg-secondary/60 hover:text-foreground"
                    >
                      <span className="flex min-w-0 items-center gap-1">
                        {open ? <ChevronDown className="size-3 shrink-0" aria-hidden="true" /> : <ChevronRight className="size-3 shrink-0" aria-hidden="true" />}
                        <span className="truncate">{group.title}</span>
                      </span>
                      <span className="shrink-0 text-[9px] font-normal tabular-nums text-muted-foreground/70">{group.items.length}</span>
                    </button>
                    {open ? (
                      <div className="mt-1 space-y-1">
                        {group.items.map((item) => {
                          const Icon = nodeIcon(item.icon, item.kind);
                          const blocked = !item.available;
                          return (
                            <div
                              key={item.kind}
                              data-node-kind={item.kind}
                              draggable={!blocked}
                              onDragStart={(e) => {
                                if (blocked) {
                                  e.preventDefault();
                                  return;
                                }
                                e.dataTransfer.setData(NODE_DRAG_TYPE, item.kind);
                                e.dataTransfer.setData("text/plain", item.kind);
                                e.dataTransfer.effectAllowed = "copy";
                                setDraggingKind(item.kind);
                              }}
                              onDragEnd={() => {
                                setDraggingKind(null);
                                setDropHover(false);
                              }}
                              title={[item.description, ...(item.hints ?? [])].filter(Boolean).join("\n")}
                              aria-disabled={blocked}
                              className={`group flex select-none items-center gap-1.5 rounded-md border px-2 py-1 text-[11px] transition-colors ${
                                blocked
                                  ? "cursor-not-allowed border-border bg-muted/30 text-muted-foreground/70"
                                  : "cursor-grab border-border bg-card hover:border-primary/40 hover:bg-primary/5 active:cursor-grabbing"
                              } ${draggingKind === item.kind ? "border-primary/50 bg-primary/10" : ""}`}
                            >
                              <Icon className="size-3.5 shrink-0 text-muted-foreground" aria-hidden="true" />
                              <span className="min-w-0 flex-1 truncate">{item.title}</span>
                              {item.debugOnly ? (
                                <span title="仅草稿/预演可用，发布时拒绝" className="shrink-0 rounded border border-[var(--warning)]/30 bg-[var(--warning-soft)] px-1 text-[9px] leading-4 text-[var(--warning)]">草稿</span>
                              ) : null}
                              {blocked ? (
                                <span title="需要安装连接器插件" className="flex shrink-0 items-center gap-0.5 text-[9px]"><LockKeyhole className="size-2.5" />需插件</span>
                              ) : (
                                <GripVertical className="size-3 shrink-0 text-muted-foreground/40 group-hover:text-muted-foreground" aria-hidden="true" />
                              )}
                            </div>
                          );
                        })}
                      </div>
                    ) : null}
                  </div>
                );
              })}
            </div>
            <div className="border-t border-border px-3 py-2 text-[10px] leading-relaxed text-muted-foreground">
              拖拽节点到画布空白处添加；拖到已有连线上会插入并自动连接两端。从节点右侧连接点拖到目标节点可建立连线。支持撤销/重做（Ctrl/⌘+Z、Ctrl/⌘+Shift+Z 或 Ctrl+Y）。
            </div>
          </aside>
        ) : null}
        <div
          data-flow-canvas
          className={`relative min-w-0 flex-1 ${dropHover ? "ring-2 ring-inset ring-primary/40" : ""}`}
          style={{ background: "var(--canvas-bg)" }}
          onDragOver={onCanvasDragOver}
          onDragLeave={onCanvasDragLeave}
          onDrop={onCanvasDrop}
        >
          <ReactFlow
            nodes={display.nodes}
            edges={display.edges}
            nodeTypes={studioNodeTypes}
            onInit={(instance) => { rfRef.current = instance; }}
            onNodesChange={handleNodesChange}
            onEdgesChange={handleEdgesChange}
            onNodeDragStop={onNodeDragStop}
            onConnect={onConnect}
            onNodeClick={onNodeClick}
            onEdgeClick={onEdgeClick}
            onPaneClick={onPaneClick}
            defaultEdgeOptions={edgeDefaults}
            fitView
            fitViewOptions={{ padding: 0.2, maxZoom: 1 }}
            minZoom={0.25}
            maxZoom={1.5}
            deleteKeyCode={null}
            proOptions={{ hideAttribution: true }}
          >
            <Background variant={BackgroundVariant.Dots} gap={18} size={1} />
            <Controls showInteractive={false} />
          </ReactFlow>
          {!nodes.length ? (
            <div className="pointer-events-none absolute inset-0 flex items-center justify-center text-xs text-muted-foreground">
              从左侧节点库拖拽节点到画布开始编排
            </div>
          ) : null}
          {draggingKind ? (
            <div className="pointer-events-none absolute right-3 top-3 rounded-md border border-primary/30 bg-card/95 px-2 py-1 text-[10px] text-muted-foreground shadow-sm backdrop-blur">
              拖到画布空白处添加；拖到连线上插入并连接两端
            </div>
          ) : null}
          {activeDataSource ? (
            <div className="pointer-events-none absolute left-3 top-3 rounded-md border border-border bg-card/90 px-2 py-1 text-[10px] text-muted-foreground shadow-sm backdrop-blur">
              关联来源核验：{String(activeDataSource.service ?? "")} · {String(activeDataSource.dataset ?? "")}
            </div>
          ) : null}
        </div>
        {inspectorOpen ? (
          <aside className="absolute inset-y-0 right-0 z-20 flex w-[320px] flex-col border-l border-border bg-card shadow-xl lg:static lg:shadow-none">
            <div className="flex h-10 shrink-0 items-center justify-between border-b border-border px-3">
              <span className="text-xs font-semibold">{selectedEdge ? "连线配置" : selectedNode ? "节点配置" : "流程配置与试运行"}</span>
              <button type="button" className="rounded p-1 text-muted-foreground hover:bg-secondary" onClick={() => setInspectorOpen(false)} aria-label="关闭配置面板">
                <X className="size-3.5" />
              </button>
            </div>
            <div className="min-h-0 flex-1 overflow-y-auto p-3">
              <Tabs value={inspectorTab} onValueChange={setInspectorTab}>
                <TabsList className="w-full">
                  <TabsTrigger value="node" className="flex-1 text-[11px]">节点</TabsTrigger>
                  <TabsTrigger value="edge" className="flex-1 text-[11px]">连线</TabsTrigger>
                  <TabsTrigger value="flow" className="flex-1 text-[11px]">MCP 设置</TabsTrigger>
                  <TabsTrigger value="run" className="flex-1 text-[11px]">运行</TabsTrigger>
                </TabsList>
                <TabsContent value="node">
                  {!selectedNode ? (
                    <div className="rounded-md border border-dashed border-border p-4 text-center text-[11px] leading-relaxed text-muted-foreground">
                      点击画布中的节点查看并编辑名称、说明和 JSON 配置。
                    </div>
                  ) : (
                    <div className="space-y-3">
                      <div className="rounded-md border border-border bg-muted/25 px-2.5 py-2">
                        <div className="flex items-start justify-between gap-2">
                          <div className="min-w-0">
                            <div className="truncate text-xs font-medium">{selectedNode.data.label}</div>
                            <div className="mt-0.5 font-mono text-[10px] text-muted-foreground">
                              {selectedItem?.title ?? selectedNode.data.kindLabel ?? selectedNode.data.kind} · {selectedNode.id}
                            </div>
                          </div>
                          <Button variant="ghost" size="icon-sm" title="删除节点（可撤销）" onClick={deleteNode}>
                            <Trash2 className="size-3.5 text-destructive" />
                          </Button>
                        </div>
                        {selectedItem?.description || selectedItem?.debugOnly || selectedItem?.requiresPlugin ? (
                          <div className="mt-1.5 space-y-1">
                            <div className="flex flex-wrap gap-1">
                              {selectedItem?.debugOnly ? (
                                <span className="rounded border border-[var(--warning)]/30 bg-[var(--warning-soft)] px-1.5 py-0.5 text-[9px] text-[var(--warning)]">草稿专用，不可发布</span>
                              ) : null}
                              {selectedItem?.requiresPlugin ? (
                                <span className={`rounded border px-1.5 py-0.5 text-[9px] ${selectedItem.available ? "border-[var(--success)]/30 bg-[var(--success-soft)] text-[var(--success)]" : "border-destructive/25 bg-destructive/8 text-destructive"}`}>
                                  {selectedItem.available ? "插件已加载" : "未安装连接器插件"}
                                </span>
                              ) : null}
                            </div>
                            {selectedItem.description ? (
                              <p className="text-[10px] leading-relaxed text-muted-foreground">{selectedItem.description}</p>
                            ) : null}
                          </div>
                        ) : null}
                      </div>
                      <Field label="节点名称">
                        <Input
                          value={selectedNode.data.label}
                          onChange={(e) => updateNode(selectedNode.id, { label: e.target.value }, {
                            label: "编辑节点名称",
                            coalesceKey: `node:${selectedNode.id}:label`,
                          })}
                        />
                      </Field>
                      <Field label="节点说明">
                        <Textarea
                          rows={2}
                          value={selectedNode.data.description ?? ""}
                          onChange={(e) => updateNode(selectedNode.id, { description: e.target.value }, {
                            label: "编辑节点说明",
                            coalesceKey: `node:${selectedNode.id}:description`,
                          })}
                          placeholder="可选说明"
                        />
                      </Field>
                      {schemaEntries.length ? (
                        <div className="space-y-2 rounded-md border border-border bg-muted/20 p-2.5">
                          <div className="text-[11px] font-medium text-muted-foreground">快捷字段</div>
                          {schemaEntries.map(([key, def]) => {
                            const label = def.title ?? key;
                            const value = selectedNode.data.config?.[key];
                            if (def.type === "boolean") {
                              return (
                                <div key={key} className="flex items-center justify-between gap-2">
                                  <div className="min-w-0">
                                    <div className="text-[11px]">{label}</div>
                                    {def.description ? <div className="text-[10px] leading-snug text-muted-foreground">{def.description}</div> : null}
                                  </div>
                                  <Switch checked={Boolean(value)} onCheckedChange={(checked) => updateConfigField(key, checked)} aria-label={label} />
                                </div>
                              );
                            }
                            const numeric = def.type === "number" || def.type === "integer";
                            return (
                              <Field key={key} label={label} hint={def.description}>
                                <Input
                                  className="h-8 font-mono text-[11px]"
                                  type={numeric ? "number" : "text"}
                                  value={value === undefined || value === null ? "" : String(value)}
                                  onChange={(e) => {
                                    if (!numeric) updateConfigField(key, e.target.value);
                                    else updateConfigField(key, e.target.value === "" ? undefined : Number(e.target.value));
                                  }}
                                />
                              </Field>
                            );
                          })}
                        </div>
                      ) : null}
                      <Field label="节点配置（JSON）" hint={selectedItem?.hints?.length ? selectedItem.hints.join(" ") : "按节点类型填写配置；快捷字段修改会同步到 JSON。"}>
                        <Textarea rows={11} className="font-mono text-[11px]" spellCheck={false} value={configText} onChange={(e) => onConfigChange(e.target.value)} />
                      </Field>
                      {configError ? <p className="rounded-md border border-destructive/25 bg-destructive/8 px-2 py-1.5 text-[11px] text-destructive" role="alert">{configError}</p> : null}
                      {selectedNode.data.config?.connectionId ? (
                        <p className="text-[11px] text-muted-foreground">
                          连接：{connectionName.get(String(selectedNode.data.config.connectionId)) ?? String(selectedNode.data.config.connectionId)}
                        </p>
                      ) : null}
                      {selectedOutput !== undefined ? (
                        <div>
                          <div className="mb-1 text-xs font-semibold">最近节点输出</div>
                          <JsonBlock value={selectedOutput} className="max-h-44" />
                        </div>
                      ) : null}
                    </div>
                  )}
                </TabsContent>
                <TabsContent value="edge">
                  {!selectedEdge ? (
                    <div className="rounded-md border border-dashed border-border p-4 text-center text-[11px] leading-relaxed text-muted-foreground">
                      点击画布中的连线查看并编辑标签、分支路由或删除连线。
                    </div>
                  ) : (
                    <div className="space-y-3">
                      <div className="rounded-md border border-border bg-muted/25 px-2.5 py-2">
                        <div className="flex items-start justify-between gap-2">
                          <div className="min-w-0">
                            <div className="truncate text-xs font-medium">
                              {selectedEdgeSource?.data.label ?? selectedEdge.source} → {selectedEdgeTarget?.data.label ?? selectedEdge.target}
                            </div>
                            <div className="mt-0.5 font-mono text-[10px] text-muted-foreground">
                              {selectedEdge.id} · {selectedEdgeSource?.data.kind ?? "?"} → {selectedEdgeTarget?.data.kind ?? "?"}
                            </div>
                          </div>
                          <Button variant="ghost" size="icon-sm" title="删除连线（可撤销）" onClick={() => deleteEdge(selectedEdge.id)}>
                            <Trash2 className="size-3.5 text-destructive" />
                          </Button>
                        </div>
                      </div>
                      <Field
                        label="连线标签（可选）"
                        hint="条件路由出边标签需与 trueLabel / falseLabel 一致；含失败/异常/补偿/error/fail 的标签只能连接补偿节点；普通顺序连线留空。"
                      >
                        <Input
                          value={selectedEdgeLabel}
                          onChange={(e) => updateEdgeLabel(selectedEdge.id, e.target.value)}
                          placeholder="留空表示普通连线；例如 已批准 / 异常补偿"
                        />
                      </Field>
                      {selectedEdgeSource?.data.kind === "switch" ? (
                        <div className="space-y-2 rounded-md border border-border bg-muted/20 p-2.5">
                          <div className="text-[11px] font-medium text-muted-foreground">条件路由分支标签</div>
                          <div className="flex flex-wrap gap-1.5">
                            <Button variant="outline" size="sm" className="h-7 text-[11px]" onClick={() => updateEdgeLabel(selectedEdge.id, switchTrueLabel)}>
                              真分支：{switchTrueLabel}
                            </Button>
                            <Button variant="outline" size="sm" className="h-7 text-[11px]" onClick={() => updateEdgeLabel(selectedEdge.id, switchFalseLabel)}>
                              假分支：{switchFalseLabel}
                            </Button>
                          </div>
                          <p className="text-[10px] leading-relaxed text-muted-foreground">
                            当前条件：<code className="font-mono">{String(selectedEdgeSource.data.config?.expression ?? "true")}</code>
                          </p>
                        </div>
                      ) : null}
                      {ERROR_EDGE_LABEL.test(selectedEdgeLabel) && selectedEdgeTarget?.data.kind !== "compensate" ? (
                        <p className="rounded-md border border-[var(--warning)]/30 bg-[var(--warning-soft)]/40 px-2 py-1.5 text-[10px] leading-relaxed text-[var(--warning)]" role="alert">
                          异常/补偿标签只能连接到「失败补偿」节点，发布校验会拒绝当前连线。
                        </p>
                      ) : null}
                    </div>
                  )}
                </TabsContent>
                <TabsContent value="flow">
                  <div className="space-y-3">
                    <div className="rounded-md border border-border bg-muted/25 px-3 py-2">
                      <div className="flex items-center justify-between gap-2">
                        <div>
                          <div className="text-xs font-medium">启用 MCP 暴露</div>
                          <div className="text-[10px] text-muted-foreground">发布后以工具名开放给获授权主体调用</div>
                        </div>
                        <Switch checked={mcpEnabled} onCheckedChange={setMcpEnabled} aria-label="启用 MCP 暴露" />
                      </div>
                    </div>
                    <Field label="MCP 工具名" hint="snake_case，全局唯一；冲突时发布将返回 409。">
                      <Input className="font-mono text-xs" value={toolName} onChange={(e) => setToolName(e.target.value)} placeholder="create_purchase_order" />
                    </Field>
                    <Field label="MCP 描述">
                      <Textarea rows={2} value={patchDescription} onChange={(e) => setPatchDescription(e.target.value)} placeholder="向客户端说明动作用途" />
                    </Field>
                    <div className="grid grid-cols-2 gap-2">
                      <Field label="风险等级">
                        <Select value={riskTier} onValueChange={(v) => setRiskTier(v as RiskTier)}>
                          <SelectTrigger><SelectValue /></SelectTrigger>
                          <SelectContent>{RISK_OPTIONS.map((r) => <SelectItem key={r.value} value={r.value}>{r.label}</SelectItem>)}</SelectContent>
                        </Select>
                      </Field>
                      <div className="flex flex-col justify-center gap-1.5 rounded-md border border-border bg-muted/25 px-2.5 py-2">
                        <span className="text-[11px] font-medium">支持预演</span>
                        <Switch checked={dryRunSupported} onCheckedChange={setDryRunSupported} aria-label="支持预演" />
                      </div>
                    </div>
                    <Field label="默认幂等键表达式" hint="例如 input.requestId；正式执行时优先使用调用方传入的 idempotencyKey。">
                      <Input className="font-mono text-xs" value={idempotencyKeyExpr} onChange={(e) => setIdempotencyKeyExpr(e.target.value)} placeholder="input.requestId" />
                    </Field>
                    <Button variant="outline" size="sm" className="w-full" disabled={patching} onClick={() => void patchMcp()}>
                      {patching ? "正在保存…" : "保存 MCP 设置"}
                    </Button>
                    <p className="text-[10px] leading-relaxed text-muted-foreground">保存 MCP 设置会将流程退回草稿，需重新点击「校验并发布」。</p>
                    <div className="border-t border-border pt-3">
                      <Field label="来源核验配置（dataSource JSON，可选）" hint='配置关联数据查询时，需使用业务主体密钥调用流程：{"service":"pg","dataset":"demo.orders","field":"order_id","inputField":"targetId"}。'>
                        <Textarea rows={5} className="font-mono text-[11px]" spellCheck={false} value={dataSourceText} onChange={(e) => updateDataSourceText(e.target.value)} placeholder="留空表示不绑定查询来源" />
                      </Field>
                      {dataSourceInvalid ? <p className="mt-1 text-[11px] text-destructive">dataSource 必须是合法 JSON 对象</p> : null}
                    </div>
                  </div>
                </TabsContent>
                <TabsContent value="run">
                  <div className="space-y-3">
                    <Field label="试运行输入（JSON 对象）" hint="控制台预演由管理员触发；正式业务调用需发布后经 MCP 业务主体密钥执行。">
                      <Textarea rows={7} className="font-mono text-[11px]" spellCheck={false} value={runInputText} onChange={(e) => setRunInputText(e.target.value)} />
                    </Field>
                    <div className="flex gap-2">
                      <Button variant="outline" size="sm" className="flex-1" disabled={running || dirty} onClick={() => void runFlow(true)}>
                        {running ? <Loader2 className="size-3.5 animate-spin" /> : <FlaskConical className="size-3.5" />} 预演
                      </Button>
                      <Button size="sm" className="flex-1" disabled={running || dirty || flow.status !== "PUBLISHED"} onClick={() => void runFlow(false)}>
                        {running ? <Loader2 className="size-3.5 animate-spin" /> : <Play className="size-3.5" />} 正式运行
                      </Button>
                    </div>
                    {dirty ? <p className="text-[11px] text-[var(--warning)]">请先保存变更后再预演或运行。</p> : null}
                    {activeDataSource ? <p className="text-[11px] text-muted-foreground">关联查询来源的流程请通过业务主体 MCP 密钥调用，控制台不执行来源预演。</p> : null}
                    {execResult ? (
                      <div className="space-y-2 rounded-md border border-border bg-muted/20 p-2.5">
                        <div className="flex flex-wrap items-center gap-2">
                          <span className="text-xs font-semibold">最近一次运行</span>
                          <StatusBadge value={execResult.status} />
                          {execResult.dryRun ? <span className="text-[10px] text-muted-foreground">预演</span> : null}
                          <span className="ml-auto text-[10px] text-muted-foreground">{formatDuration(execResult.durationMs)}</span>
                        </div>
                        {execResult.error ? <p className="text-[11px] text-destructive">{execResult.error}</p> : null}
                        {execResult.approvalId ? <p className="text-[11px] text-muted-foreground">审批单：<code className="font-mono">{execResult.approvalId}</code></p> : null}
                        {execResult.callbackPath ? (
                          <div className="space-y-1 rounded-md border border-[var(--warning)]/30 bg-[var(--warning-soft)]/40 p-2 text-[11px]">
                            <div className="font-semibold">等待外部回调</div>
                            <div className="break-all">回调地址：<code className="font-mono">{execResult.callbackPath}</code></div>
                            {execResult.callbackToken ? <div className="break-all">一次性令牌：<code className="font-mono">{execResult.callbackToken}</code></div> : null}
                            {typeof execResult.waitExpiresAt === "number" ? <div className="text-muted-foreground">有效期至：{formatDate(execResult.waitExpiresAt * 1000)}</div> : null}
                            <div className="text-[10px] leading-relaxed text-muted-foreground">令牌仅展示一次；外部系统向回调地址 POST JSON 后执行从等待节点恢复。</div>
                          </div>
                        ) : null}
                        {(execResult.steps ?? []).length > 0 ? (
                          <div className="space-y-1.5">
                            {execResult.steps!.map((step, idx) => (
                              <div key={`${step.nodeId}-${idx}`} className="rounded border border-border bg-card px-2 py-1.5 text-[11px]">
                                <div className="flex items-center gap-2">
                                  <span className="font-medium">{step.nodeName}</span>
                                  <span className="ml-auto text-[10px] text-muted-foreground">{step.status} · {formatDuration(step.durationMs)}</span>
                                </div>
                                {step.error ? <div className="mt-1 text-destructive">{step.error}</div> : null}
                              </div>
                            ))}
                          </div>
                        ) : null}
                        <div>
                          <div className="mb-1 text-[11px] font-semibold">最终输出</div>
                          <JsonBlock value={execResult.output} className="max-h-44" />
                        </div>
                      </div>
                    ) : (
                      <div className="flex items-start gap-2 rounded-md border border-dashed border-border px-3 py-3 text-[11px] leading-relaxed text-muted-foreground">
                        <Braces className="mt-0.5 size-3.5 shrink-0" />
                        预演不会产生外部副作用；高风险流程会返回审批要求。点击「预演」查看节点执行路径、输出与拟写入摘要。
                      </div>
                    )}
                  </div>
                </TabsContent>
              </Tabs>
            </div>
          </aside>
        ) : null}
      </div>
    </div>
  );
}
