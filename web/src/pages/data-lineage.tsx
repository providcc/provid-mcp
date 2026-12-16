import { useCallback, useEffect, useMemo, useState } from "react";
import {
  Background,
  BackgroundVariant,
  Controls,
  MarkerType,
  MiniMap,
  ReactFlow,
  type Edge,
  type Node,
  type NodeProps,
} from "@xyflow/react";
import { GitFork, RefreshCw, Search } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, JsonBlock } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Badge } from "@/components/ui/badge";
import { api } from "@/lib/api";
import type { DataState } from "@/types";

type LineageNode = {
  id: string;
  schema?: string;
  table?: string;
  kind?: string;
  status?: string;
  refresh?: string;
  sync?: string;
  published?: boolean;
  columnCount?: number;
  metricCount?: number;
  scopeColumn?: string;
};

type Subgraph = {
  service: string;
  anchor: string;
  upDepth?: number;
  downDepth?: number;
  truncated?: boolean;
  nodes: LineageNode[];
  edges: { from: string; to: string; relation: string }[];
};

type NodeOption = {
  id: string;
  schema?: string;
  table?: string;
  kind?: string;
  service?: string;
  upCount?: number;
  downCount?: number;
};

type FlowNodeData = { label: string; subtitle: string; kind: string; status?: string; published?: boolean; selected?: boolean };

function lineageFlowNode({ data }: NodeProps) {
  const d = data as FlowNodeData;
  return (
    <div className={`min-w-[180px] rounded-md border bg-card px-2.5 py-1.5 shadow-sm ${d.selected ? "border-primary ring-2 ring-primary/25" : "border-border"}`}>
      <div className="flex items-center justify-between gap-2">
        <span className="truncate text-xs font-medium">{d.label}</span>
        <span className="rounded border border-border bg-muted/50 px-1 py-0.5 text-[9px] text-muted-foreground">{d.kind}</span>
      </div>
      <div className="mt-0.5 truncate text-[10px] text-muted-foreground">{d.subtitle}</div>
      {d.published !== undefined ? (
        <div className={`mt-0.5 text-[9px] ${d.published ? "text-[var(--success)]" : "text-muted-foreground"}`}>{d.published ? "已发布" : "已停发"}</div>
      ) : d.status ? <div className="mt-0.5 text-[9px] text-muted-foreground">{d.status}</div> : null}
    </div>
  );
}

const nodeTypes = { lineage: lineageFlowNode };

const relLabel: Record<string, string> = {
  RELEASE: "同源上游",
  MV_SOURCE: "物化视图",
  VIEW_SOURCE: "视图依赖",
  PARTITION_OF: "分区归属",
  FK_REF: "外键引用",
};

function layoutSubgraph(subgraph: Subgraph, selectedId: string | null): { nodes: Node[]; edges: Edge[] } {
  const ids = subgraph.nodes.map((n) => n.id);
  const rank = new Map<string, number>();
  ids.forEach((id) => rank.set(id, 0));
  const forward = new Map<string, string[]>();
  for (const e of subgraph.edges) forward.set(e.from, [...(forward.get(e.from) ?? []), e.to]);
  for (let pass = 0; pass < ids.length; pass++) {
    let changed = false;
    for (const e of subgraph.edges) {
      const a = rank.get(e.from) ?? 0;
      const b = rank.get(e.to) ?? 0;
      if (b < a + 1 && a + 1 < 10) {
        rank.set(e.to, a + 1);
        changed = true;
      }
    }
    if (!changed) break;
  }
  const columns = new Map<number, LineageNode[]>();
  for (const n of subgraph.nodes) {
    const col = rank.get(n.id) ?? 0;
    columns.set(col, [...(columns.get(col) ?? []), n]);
  }
  const nodes: Node[] = [];
  [...columns.entries()].sort((a, b) => a[0] - b[0]).forEach(([col, list]) => {
    list.forEach((n, row) => {
      const kindLabel = n.kind === "RELEASE" ? "数据集" : n.kind ?? "对象";
      nodes.push({
        id: n.id,
        type: "lineage",
        position: { x: col * 250, y: (row - (list.length - 1) / 2) * 96 },
        data: {
          label: n.table ? `${n.schema ? n.schema + "." : ""}${n.table}` : n.id,
          subtitle: n.kind === "RELEASE"
            ? `${n.columnCount ?? 0} 列 · ${n.metricCount ?? 0} 指标`
            : n.refresh || n.sync || n.id,
          kind: kindLabel,
          status: n.status,
          published: n.kind === "RELEASE" ? n.published : undefined,
          selected: selectedId === n.id,
        },
      });
    });
  });
  const edges: Edge[] = subgraph.edges.map((e, idx) => ({
    id: `e-${idx}-${e.from}-${e.to}-${e.relation}`,
    source: e.from,
    target: e.to,
    label: relLabel[e.relation] ?? e.relation,
    type: "smoothstep",
    markerEnd: { type: MarkerType.ArrowClosed, width: 14, height: 14 },
    style: { strokeWidth: 1.4 },
  }));
  return { nodes, edges };
}

export function DataLineagePage() {
  const [state, setState] = useState<DataState | null>(null);
  const [mode, setMode] = useState<"governed" | "live">("governed");
  const [service, setService] = useState("");
  const [query, setQuery] = useState("");
  const [options, setOptions] = useState<NodeOption[]>([]);
  const [searching, setSearching] = useState(false);
  const [anchor, setAnchor] = useState("");
  const [upDepth, setUpDepth] = useState("2");
  const [downDepth, setDownDepth] = useState("2");
  const [subgraph, setSubgraph] = useState<Subgraph | null>(null);
  const [loading, setLoading] = useState(false);
  const [selectedId, setSelectedId] = useState<string | null>(null);

  useEffect(() => {
    void api<DataState>("/api/data/state").then((s) => {
      setState(s);
      const first = Object.keys(s.sources ?? {})[0];
      if (first) setService((cur) => cur || first);
    }).catch(() => {});
  }, []);

  const sources = Object.keys(state?.sources ?? {});

  const searchNodes = useCallback(async () => {
    if (!service) return;
    setSearching(true);
    try {
      const params = new URLSearchParams({ service, mode, q: query.trim(), page: "1", pageSize: "40" });
      const page = await api<{ items: NodeOption[] }>(`/api/data/lineage/nodes?${params.toString()}`);
      setOptions(page.items ?? []);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "检索血缘节点失败");
    } finally {
      setSearching(false);
    }
  }, [service, mode, query]);

  useEffect(() => {
    void searchNodes();
  }, [searchNodes]);

  const loadSubgraph = useCallback(async (targetAnchor: string) => {
    if (!service || !targetAnchor) return;
    setLoading(true);
    try {
      const params = new URLSearchParams({
        service,
        anchor: targetAnchor,
        mode,
        up: upDepth,
        down: downDepth,
        includeFk: "true",
      });
      const payload = await api<Subgraph>(`/api/data/lineage/subgraph?${params.toString()}`);
      setSubgraph(payload);
      setSelectedId(targetAnchor);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载血缘子图失败");
    } finally {
      setLoading(false);
    }
  }, [service, mode, upDepth, downDepth]);

  const graph = useMemo(() => (subgraph ? layoutSubgraph(subgraph, selectedId) : { nodes: [], edges: [] }), [subgraph, selectedId]);
  const selectedNode = subgraph?.nodes.find((n) => n.id === selectedId);

  return (
    <PageContainer>
      <PageHeader
        title="血缘图谱"
        description="支持已发布数据集之间的同源血缘，以及从 PostgreSQL / MySQL / Doris 实库拓扑发现生成的对象级依赖。"
        actions={
          <Button variant="outline" size="sm" onClick={() => void loadSubgraph(anchor)} disabled={!anchor || !service}>
            <RefreshCw className="size-3.5" /> 刷新子图
          </Button>
        }
      />
      {sources.length === 0 && state ? (
        <EmptyState icon={GitFork} title="尚未配置数据源" description="请先到「数据源管理」登记 PostgreSQL、MySQL 或 Doris 连接。" />
      ) : (
        <>
          <SectionCard title="检索与布局" description="选择数据源与血缘模式，检索锚点对象后可查看上下游 1~4 跳局部子图。">
            <div className="flex flex-wrap items-end gap-3">
              <div className="space-y-1.5">
                <div className="text-[11px] font-medium text-muted-foreground">血缘模式</div>
                <div className="flex rounded-md border border-border bg-secondary p-0.5">
                  {(["governed", "live"] as const).map((m) => (
                    <button key={m} type="button" onClick={() => { setMode(m); setSubgraph(null); setAnchor(""); }}
                      className={`rounded-sm px-2.5 py-1 text-xs font-medium transition-colors ${mode === m ? "bg-card text-foreground shadow-xs" : "text-muted-foreground"}`}>
                      {m === "governed" ? "已发布血缘" : "实库拓扑"}
                    </button>
                  ))}
                </div>
              </div>
              <div className="space-y-1.5">
                <div className="text-[11px] font-medium text-muted-foreground">数据源</div>
                <Select value={service} onValueChange={(v) => { setService(v); setSubgraph(null); setAnchor(""); }}>
                  <SelectTrigger className="w-36"><SelectValue /></SelectTrigger>
                  <SelectContent>
                    {sources.map((s) => <SelectItem key={s} value={s}>{s}</SelectItem>)}
                  </SelectContent>
                </Select>
              </div>
              <div className="space-y-1.5">
                <div className="text-[11px] font-medium text-muted-foreground">上游深度</div>
                <Select value={upDepth} onValueChange={setUpDepth}>
                  <SelectTrigger className="w-20"><SelectValue /></SelectTrigger>
                  <SelectContent>{[1, 2, 3, 4].map((n) => <SelectItem key={n} value={String(n)}>{n} 跳</SelectItem>)}</SelectContent>
                </Select>
              </div>
              <div className="space-y-1.5">
                <div className="text-[11px] font-medium text-muted-foreground">下游深度</div>
                <Select value={downDepth} onValueChange={setDownDepth}>
                  <SelectTrigger className="w-20"><SelectValue /></SelectTrigger>
                  <SelectContent>{[1, 2, 3, 4].map((n) => <SelectItem key={n} value={String(n)}>{n} 跳</SelectItem>)}</SelectContent>
                </Select>
              </div>
              <div className="min-w-52 flex-1 space-y-1.5">
                <div className="text-[11px] font-medium text-muted-foreground">检索锚点表 / 数据集</div>
                <div className="flex gap-2">
                  <div className="relative flex-1">
                    <Search className="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-muted-foreground" />
                    <Input className="pl-8" value={query} onChange={(e) => setQuery(e.target.value)} onKeyDown={(e) => { if (e.key === "Enter") void searchNodes(); }} placeholder="输入表名或数据集关键字" />
                  </div>
                  <Button variant="outline" size="sm" onClick={() => void searchNodes()} disabled={searching}>{searching ? "检索中…" : "检索"}</Button>
                </div>
              </div>
            </div>
            <div className="mt-3 max-h-32 overflow-y-auto rounded-md border border-border">
              {options.length === 0 ? (
                <p className="px-3 py-3 text-xs text-muted-foreground">没有找到候选对象，请调整关键字或先在「数据源管理」采集实库血缘。</p>
              ) : (
                <div className="divide-y divide-border/70">
                  {options.map((o) => (
                    <div key={o.id} className={`flex items-center justify-between gap-2 px-3 py-1.5 text-xs ${anchor === o.id ? "bg-primary/8" : ""}`}>
                      <button type="button" className="min-w-0 flex-1 text-left" onClick={() => { setAnchor(o.id); void loadSubgraph(o.id); }}>
                        <span className="font-mono text-[11px] font-medium">{o.id}</span>
                        <span className="ml-2 text-[10px] text-muted-foreground">{o.schema}{o.table ? `.${o.table}` : ""} · {o.kind}</span>
                      </button>
                      <div className="flex shrink-0 items-center gap-2 text-[10px] text-muted-foreground">
                        {o.upCount !== undefined ? <span>上游 {o.upCount}</span> : null}
                        {o.downCount !== undefined ? <span>下游 {o.downCount}</span> : null}
                        <button type="button" className="rounded border border-border px-1.5 py-0.5 hover:bg-secondary" onClick={() => { setAnchor(o.id); void loadSubgraph(o.id); }}>查看</button>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>
            {mode === "live" ? (
              <p className="mt-2 text-[11px] text-muted-foreground">实库拓扑来自系统目录血缘采集。请在「数据源管理」中使用只读账号执行「采集血缘」。支持视图、物化视图、分区与外键关系。</p>
            ) : (
              <p className="mt-2 text-[11px] text-muted-foreground">已发布血缘来自数据集发布时登记的同源上游关系，仅展示当前管理员可见的发布定义。</p>
            )}
          </SectionCard>

          <SectionCard
            title="血缘子图"
            description={subgraph ? `锚点 ${subgraph.anchor} · ${subgraph.nodes.length} 个节点 · ${subgraph.edges.length} 条关系${subgraph.truncated ? " · 结果已截断" : ""}` : "选择锚点对象后查看局部血缘。"}
          >
            {loading ? (
              <LoadingBlock label="正在加载血缘子图…" />
            ) : !subgraph ? (
              <EmptyState icon={GitFork} title="尚未选择锚点对象" description="在上方检索并点击一个表或数据集，查看上下游依赖关系。" />
            ) : subgraph.nodes.length === 0 ? (
              <EmptyState icon={GitFork} title="该对象没有可展示的血缘" description="可能尚未登记上游关系或未执行实库血缘采集。" />
            ) : (
              <div className="grid gap-3 xl:grid-cols-[1fr_280px]">
                <div className="h-[460px] overflow-hidden rounded-md border border-border" style={{ background: "var(--canvas-bg)" }}>
                  <ReactFlow
                    nodes={graph.nodes}
                    edges={graph.edges}
                    nodeTypes={nodeTypes}
                    fitView
                    fitViewOptions={{ padding: 0.2, maxZoom: 1 }}
                    minZoom={0.15}
                    maxZoom={1.6}
                    nodesDraggable={false}
                    nodesConnectable={false}
                    elementsSelectable
                    onNodeClick={(_, node) => setSelectedId(node.id)}
                  >
                    <Background variant={BackgroundVariant.Dots} gap={18} size={1} />
                    <Controls showInteractive={false} />
                    <MiniMap pannable zoomable nodeStrokeWidth={2} />
                  </ReactFlow>
                </div>
                <div className="space-y-2.5">
                  <div className="rounded-md border border-border bg-card p-3">
                    <div className="text-xs font-semibold">对象详情</div>
                    {selectedNode ? (
                      <div className="mt-2 space-y-1.5 text-xs">
                        <div className="break-all font-mono text-[11px] font-medium">{selectedNode.id}</div>
                        <div className="flex flex-wrap gap-1">
                          <Badge variant="outline">{selectedNode.kind ?? "对象"}</Badge>
                          {selectedNode.published !== undefined ? <Badge variant={selectedNode.published ? "success" : "secondary"}>{selectedNode.published ? "已发布" : "已停发"}</Badge> : null}
                        </div>
                        <div className="text-[11px] text-muted-foreground">命名空间：{selectedNode.schema || "—"}</div>
                        <div className="text-[11px] text-muted-foreground">名称：{selectedNode.table || "—"}</div>
                        {selectedNode.scopeColumn ? <div className="text-[11px] text-muted-foreground">隔离列：{selectedNode.scopeColumn}</div> : null}
                        {selectedNode.refresh ? <div className="text-[11px] text-muted-foreground">刷新：{selectedNode.refresh}</div> : null}
                        {selectedNode.status ? <div className="text-[11px] text-muted-foreground">状态：{selectedNode.status}</div> : null}
                      </div>
                    ) : (
                      <p className="mt-1.5 text-[11px] text-muted-foreground">点击画布节点查看详情。</p>
                    )}
                  </div>
                  <div className="rounded-md border border-border bg-card p-3">
                    <div className="mb-1.5 text-xs font-semibold">关系列表</div>
                    <div className="max-h-64 space-y-1 overflow-y-auto">
                      {subgraph.edges.map((e, idx) => (
                        <div key={`${e.from}-${e.to}-${idx}`} className="rounded border border-border/70 bg-muted/25 px-2 py-1 text-[10px]">
                          <div className="break-all font-mono">{e.from} → {e.to}</div>
                          <div className="text-muted-foreground">{relLabel[e.relation] ?? e.relation}</div>
                        </div>
                      ))}
                    </div>
                  </div>
                  <JsonBlock value={subgraph} className="max-h-32" />
                </div>
              </div>
            )}
          </SectionCard>
        </>
      )}
    </PageContainer>
  );
}
