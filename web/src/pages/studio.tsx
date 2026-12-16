import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Background,
  BackgroundVariant,
  Controls,
  ReactFlow,
  addEdge,
  useEdgesState,
  useNodesState,
  type Connection as XYConnection,
  type ReactFlowInstance,
  type NodeMouseHandler,
} from "@xyflow/react";
import {
  ArrowLeft,
  Braces,
  FlaskConical,
  LayoutPanelLeft,
  Loader2,
  Network,
  PanelRight,
  Play,
  Plus,
  Save,
  Trash2,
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
import { studioNodeTypes } from "@/components/flow-node-card";
import { api } from "@/lib/api";
import { formatDuration } from "@/lib/format";
import { useRouter } from "@/lib/router";
import {
  CARD_HEIGHT,
  EDGE_MARKER,
  EDGE_STYLE,
  KIND_META,
  PALETTE_GROUPS,
  RISK_OPTIONS,
  appendPosition,
  arrange,
  canvasGraph,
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
import type { ConnectionRecord, ExecutionRecord, FlowDsl, FlowRecord, RiskTier } from "@/types";

const edgeDefaults = {
  type: "smoothstep",
  markerEnd: EDGE_MARKER,
  style: EDGE_STYLE,
  labelStyle: { fill: "var(--muted-foreground)", fontSize: 11, fontWeight: 500 },
  labelBgStyle: { fill: "var(--canvas-bg)" },
  labelBgPadding: [5, 2] as [number, number],
  labelBgBorderRadius: 4,
};

const KIND_HINTS: Record<string, string> = {
  mcp_action: "inputSchema 定义 MCP 输入契约；toolName 通常由流程发布设置中的工具名决定。",
  webhook: "inputSchema 定义输入结构，可作为入口预留。",
  schedule: "配置 cron 与 timezone。",
  http: "配置 connectionId 或静态 url、method、path、bodyJson；支持 {{input.x}} 模板。",
  soap: "配置 connectionId、operation 与可选 envelopeTemplate。",
  postgres: "配置 connectionId、sql 与 expectedRows（默认 1 行）。SQL 使用 {{input.x}} 参数占位并由绑定参数执行。",
  mysql: "配置 connectionId、sql 与 expectedRows（默认 1 行）。SQL 使用 {{input.x}} 参数占位并由绑定参数执行。",
  doris: "配置 connectionId、table、batchSize 与 sql。",
  im_bot: "配置 connectionId 与 message 消息模板。",
  mapping: "配置 mappings：目标字段 → 模板字符串，例如 {\"targetId\":\"{{input.targetId}}\"}。",
  xml_json: "配置 mode（json_to_xml / xml_to_json）与 rootTag。",
  schema_validate: "配置 schema JSON Schema，用于校验上游输出。",
  script: "配置受限表达式 expression，无副作用。",
  switch: "配置 expression、trueLabel、falseLabel；两条出边标签需与分支标签一致。",
  approval: "配置 message 审批说明与 timeoutSec；高风险流程所有写入路径都必须先经过审批节点。",
  compensate: "配置实际逆向写入（connectionId + method/path/bodyJson 或 sql）或 note；仅备注的补偿节点禁止发布。",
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
        const [f, c] = await Promise.all([
          api<FlowRecord>(`/api/action/flows/${encodeURIComponent(flowId)}`),
          api<ConnectionRecord[]>("/api/action/connections").catch(() => [] as ConnectionRecord[]),
        ]);
        if (!alive) return;
        setFlow(f);
        setConnections(c);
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
  if (error || !flow) {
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
  return <StudioWorkspace key={flow.id} flow={flow} connections={connections} onFlowUpdated={setFlow} onChanged={onChanged} />;
}

function StudioWorkspace({
  flow,
  connections,
  onFlowUpdated,
  onChanged,
}: {
  flow: FlowRecord;
  connections: ConnectionRecord[];
  onFlowUpdated: (flow: FlowRecord) => void;
  onChanged: () => void;
}) {
  const initial = useMemo(() => ({
    nodes: toStudioNodes(flow.dsl),
    edges: toStudioEdges(flow.dsl),
  }), [flow.dsl]);
  const [nodes, setNodes, onNodesChange] = useNodesState<StudioNode>(initial.nodes);
  const [edges, setEdges, onEdgesChange] = useEdgesState<StudioEdge>(initial.edges);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [paletteOpen, setPaletteOpen] = useState(false);
  const [inspectorOpen, setInspectorOpen] = useState(false);
  const [inspectorTab, setInspectorTab] = useState("node");
  const [dirty, setDirty] = useState(false);
  const [saving, setSaving] = useState(false);
  const [running, setRunning] = useState(false);
  const [execResult, setExecResult] = useState<ExecutionRecord | null>(null);
  const [runInputText, setRunInputText] = useState(() => JSON.stringify(sampleInputFromSchema(flow.dsl), null, 2));
  const [configText, setConfigText] = useState("");
  const [configError, setConfigError] = useState("");
  const [dataSourceText, setDataSourceText] = useState(() =>
    flow.dsl.dataSource ? JSON.stringify(flow.dsl.dataSource, null, 2) : "",
  );
  const [mcpEnabled, setMcpEnabled] = useState(flow.mcpEnabled);
  const [riskTier, setRiskTier] = useState<RiskTier>(flow.riskTier);
  const [dryRunSupported, setDryRunSupported] = useState(flow.dryRunSupported);
  const [toolName, setToolName] = useState(flow.toolName);
  const [idempotencyKeyExpr, setIdempotencyKeyExpr] = useState(flow.idempotencyKeyExpr);
  const [patchDescription, setPatchDescription] = useState(flow.dsl.description ?? flow.description ?? "");
  const [patching, setPatching] = useState(false);
  const rfRef = useRef<ReactFlowInstance<StudioNode, StudioEdge> | null>(null);

  const display = useMemo(() => canvasGraph(nodes, edges), [nodes, edges]);
  const selectedNode = useMemo(() => nodes.find((n) => n.id === selectedId) ?? null, [nodes, selectedId]);
  const connectionName = useMemo(() => new Map(connections.map((c) => [c.id, c.name])), [connections]);

  useEffect(() => {
    if (!selectedNode) {
      setConfigText("");
      setConfigError("");
      return;
    }
    setConfigText(JSON.stringify(selectedNode.data.config ?? {}, null, 2));
    setConfigError("");
  }, [selectedId]);

  const dataSourceParse = useMemo(() => parseObject(dataSourceText), [dataSourceText]);
  const dataSourceInvalid = !dataSourceParse.ok;

  const fit = useCallback(() => {
    window.requestAnimationFrame(() => rfRef.current?.fitView({ padding: 0.2, maxZoom: 1 }));
  }, []);

  const onConnect = useCallback((connection: XYConnection) => {
    setEdges((eds) => addEdge({
      ...connection,
      id: `e_${crypto.randomUUID().slice(0, 8)}`,
      type: "smoothstep",
      markerEnd: EDGE_MARKER,
      style: EDGE_STYLE,
    }, eds));
    setDirty(true);
  }, [setEdges]);

  const onNodeClick: NodeMouseHandler<StudioNode> = useCallback((_, node) => {
    if (node.data.end) return;
    setSelectedId(node.id);
    setInspectorOpen(true);
    setInspectorTab("node");
  }, []);

  const updateNode = useCallback((id: string, patch: Partial<FlowNodeData>) => {
    setNodes((nds) => nds.map((nd) => (nd.id === id ? { ...nd, data: { ...nd.data, ...patch } } : nd)));
    setDirty(true);
  }, [setNodes]);

  const onConfigChange = (text: string) => {
    setConfigText(text);
    if (!selectedNode) return;
    try {
      const parsed = JSON.parse(text || "{}");
      if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) throw new Error("配置必须是 JSON 对象");
      setConfigError("");
      updateNode(selectedNode.id, { config: parsed as Record<string, unknown> });
    } catch (err) {
      setConfigError(err instanceof Error ? err.message : "配置不是合法 JSON 对象");
    }
  };

  const addNode = (kind: string, label: string, category: NodeCategory) => {
    const pos = appendPosition(nodes, selectedNode);
    const node = makeNode(kind, label, category, pos.x, pos.y);
    setNodes((prev) => [...prev, node]);
    setSelectedId(node.id);
    setInspectorOpen(true);
    setInspectorTab("node");
    setPaletteOpen(false);
    setDirty(true);
    window.setTimeout(fit, 30);
  };

  const deleteNode = () => {
    if (!selectedNode) return;
    if (!window.confirm(`确认删除节点「${selectedNode.data.label}」及其连线？`)) return;
    setNodes((list) => list.filter((n) => n.id !== selectedNode.id));
    setEdges((list) => list.filter((e) => e.source !== selectedNode.id && e.target !== selectedNode.id));
    setSelectedId(null);
    setDirty(true);
  };

  const arrangeCanvas = () => {
    setNodes((list) => arrange(list, edges));
    setDirty(true);
    window.setTimeout(fit, 30);
  };

  async function save(status: "DRAFT" | "PUBLISHED") {
    if (saving) return;
    if (dataSourceInvalid || configError) {
      toast.error("请先修正 JSON 配置错误");
      return;
    }
    setSaving(true);
    try {
      const dsl = toDsl(nodes, edges, flow.dsl, dataSourceParse.ok ? dataSourceParse.value : undefined);
      const updated = await api<FlowRecord>(`/api/action/flows/${flow.id}`, {
        method: "PUT",
        body: { dsl, status },
      });
      onFlowUpdated(updated);
      setDirty(false);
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
    setNodes((prev) => prev.map((n) => ({ ...n, data: { ...n.data, status: "idle", durationMs: undefined } })));
    try {
      const res = await api<ExecutionRecord>(`/api/action/flows/${flow.id}/run`, {
        method: "POST",
        body: { dryRun, input },
      });
      setExecResult(res);
      setNodes((prev) => prev.map((n) => {
        const step = res.steps?.find((s) => s.nodeId === n.id);
        return step ? { ...n, data: { ...n.data, status: step.status, durationMs: step.durationMs } } : n;
      }));
      setInspectorOpen(true);
      setInspectorTab("run");
      if (res.status === "SUCCESS") {
        toast.success(dryRun ? (res.approvalRequired ? "预演完成：正式执行需人工审批" : "预演通过") : "流程执行成功");
      } else if (res.status === "WAITING_APPROVAL") {
        toast.info(`已挂起等待人工审批，审批单 ${res.approvalId ?? ""}`);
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
          <aside className="absolute inset-y-0 left-0 z-20 flex w-52 flex-col border-r border-border bg-card shadow-xl lg:static lg:shadow-none">
            <div className="flex h-10 items-center justify-between border-b border-border px-3">
              <span className="text-xs font-semibold">节点库</span>
              <button type="button" className="rounded p-1 text-muted-foreground hover:bg-secondary" onClick={() => setPaletteOpen(false)} aria-label="关闭节点库">
                <X className="size-3.5" />
              </button>
            </div>
            <div className="flex-1 space-y-3 overflow-y-auto p-2.5">
              {PALETTE_GROUPS.map((group) => (
                <div key={group.title}>
                  <div className="mb-1 px-1 text-[10px] font-medium text-muted-foreground">{group.title}</div>
                  <div className="space-y-1">
                    {group.kinds.map((item) => (
                      <button key={item.kind} type="button" onClick={() => addNode(item.kind, item.label, item.category)}
                        className="flex w-full items-center gap-2 rounded-md border border-border bg-card px-2 py-1.5 text-left text-[11px] transition-colors hover:border-primary/40 hover:bg-primary/5">
                        <Plus className="size-3 text-primary" />
                        <span className="truncate">{item.label}</span>
                      </button>
                    ))}
                  </div>
                </div>
              ))}
            </div>
            <div className="border-t border-border px-3 py-2 text-[10px] leading-relaxed text-muted-foreground">
              点击添加节点；从节点右侧连接点拖拽到目标节点左侧可建立连线。连线标签用于条件分支与错误补偿。
            </div>
          </aside>
        ) : null}
        <div className="relative min-w-0 flex-1" style={{ background: "var(--canvas-bg)" }}>
          <ReactFlow
            nodes={display.nodes}
            edges={display.edges}
            nodeTypes={studioNodeTypes}
            onInit={(instance) => { rfRef.current = instance; }}
            onNodesChange={onNodesChange}
            onEdgesChange={onEdgesChange}
            onNodeDragStart={() => setDirty(true)}
            onNodesDelete={() => setDirty(true)}
            onEdgesDelete={() => setDirty(true)}
            onConnect={onConnect}
            onNodeClick={onNodeClick}
            defaultEdgeOptions={edgeDefaults}
            fitView
            fitViewOptions={{ padding: 0.2, maxZoom: 1 }}
            minZoom={0.25}
            maxZoom={1.5}
            deleteKeyCode={["Backspace", "Delete"]}
            proOptions={{ hideAttribution: true }}
          >
            <Background variant={BackgroundVariant.Dots} gap={18} size={1} />
            <Controls showInteractive={false} />
          </ReactFlow>
          {!nodes.length ? (
            <div className="pointer-events-none absolute inset-0 flex items-center justify-center text-xs text-muted-foreground">
              从节点库添加节点开始编排
            </div>
          ) : null}
          {flow.dsl.dataSource ? (
            <div className="pointer-events-none absolute left-3 top-3 rounded-md border border-border bg-card/90 px-2 py-1 text-[10px] text-muted-foreground shadow-sm backdrop-blur">
              关联来源核验：{String(flow.dsl.dataSource.service ?? "")} · {String(flow.dsl.dataSource.dataset ?? "")}
            </div>
          ) : null}
        </div>
        {inspectorOpen ? (
          <aside className="absolute inset-y-0 right-0 z-20 flex w-[320px] flex-col border-l border-border bg-card shadow-xl lg:static lg:shadow-none">
            <div className="flex h-10 shrink-0 items-center justify-between border-b border-border px-3">
              <span className="text-xs font-semibold">{selectedNode ? "节点配置" : "流程配置与试运行"}</span>
              <button type="button" className="rounded p-1 text-muted-foreground hover:bg-secondary" onClick={() => setInspectorOpen(false)} aria-label="关闭配置面板">
                <X className="size-3.5" />
              </button>
            </div>
            <div className="min-h-0 flex-1 overflow-y-auto p-3">
              <Tabs value={inspectorTab} onValueChange={setInspectorTab}>
                <TabsList className="w-full">
                  <TabsTrigger value="node" className="flex-1">节点</TabsTrigger>
                  <TabsTrigger value="flow" className="flex-1">MCP 设置</TabsTrigger>
                  <TabsTrigger value="run" className="flex-1">运行</TabsTrigger>
                </TabsList>
                <TabsContent value="node">
                  {!selectedNode ? (
                    <div className="rounded-md border border-dashed border-border p-4 text-center text-[11px] leading-relaxed text-muted-foreground">
                      点击画布中的节点查看并编辑名称、说明和 JSON 配置。
                    </div>
                  ) : (
                    <div className="space-y-3">
                      <div className="flex items-start justify-between gap-2 rounded-md border border-border bg-muted/25 px-2.5 py-2">
                        <div className="min-w-0">
                          <div className="truncate text-xs font-medium">{selectedNode.data.label}</div>
                          <div className="mt-0.5 font-mono text-[10px] text-muted-foreground">
                            {KIND_META[selectedNode.data.kind]?.label ?? selectedNode.data.kind} · {selectedNode.id}
                          </div>
                        </div>
                        <Button variant="ghost" size="icon-sm" title="删除节点" onClick={deleteNode}>
                          <Trash2 className="size-3.5 text-destructive" />
                        </Button>
                      </div>
                      <Field label="节点名称">
                        <Input value={selectedNode.data.label} onChange={(e) => updateNode(selectedNode.id, { label: e.target.value })} />
                      </Field>
                      <Field label="节点说明">
                        <Textarea rows={2} value={selectedNode.data.description ?? ""} onChange={(e) => updateNode(selectedNode.id, { description: e.target.value })} placeholder="可选说明" />
                      </Field>
                      <Field label="节点配置（JSON）" hint={KIND_HINTS[selectedNode.data.kind] ?? "按节点类型填写配置。"}>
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
                        <Textarea rows={5} className="font-mono text-[11px]" spellCheck={false} value={dataSourceText} onChange={(e) => { setDataSourceText(e.target.value); setDirty(true); }} placeholder="留空表示不绑定查询来源" />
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
                    {flow.dsl.dataSource ? <p className="text-[11px] text-muted-foreground">关联查询来源的流程请通过业务主体 MCP 密钥调用，控制台不执行来源预演。</p> : null}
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
