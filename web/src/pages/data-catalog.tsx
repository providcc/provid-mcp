import { useCallback, useEffect, useState } from "react";
import { LibraryBig, Plus, RefreshCw, Search, Settings2 } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, Field, JsonBlock, StatusBadge } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { Textarea } from "@/components/ui/textarea";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import { formatDate, formatNumber } from "@/lib/format";
import type { DataState } from "@/types";

type ReleaseSummary = {
  service: string;
  dataset: string;
  namespace: string;
  table: string;
  scopeColumn?: string | null;
  columnCount: number;
  metricCount: number;
  version: number;
  published: boolean;
  primaryKey?: string | null;
  dataVersion?: string | null;
  upstreams?: string[];
};

type MetricRow = {
  service: string;
  dataset: string;
  id: string;
  name: string;
  function: string;
  field: string;
  denominator?: string | null;
  unit?: string | null;
  dateField?: string | null;
  grain: string;
  completeThrough?: string | null;
  description?: string | null;
};

type ReleaseBody = {
  service: string;
  dataset: string;
  namespace: string;
  table: string;
  columns: string[];
  metric?: string | null;
  amount?: string | null;
  version: number;
  published: boolean;
  metrics: {
    id: string;
    name: string;
    function: string;
    field: string;
    denominator?: string | null;
    unit?: string | null;
    dateField?: string | null;
    grain: string;
    completeThrough?: string | null;
    denominatorThrough?: string | null;
    description?: string | null;
    timeZone?: string | null;
    currency?: string | null;
  }[];
  primaryKey?: string | null;
  dataVersion?: string | null;
  upstreams: string[];
  comments: Record<string, string>;
  scopeColumn?: string | null;
};

type Page<T> = { items: T[]; total: number; page: number; pageSize: number };

const defaultMetricJson = JSON.stringify(
  [{ id: "total_amount", name: "总金额", function: "sum", field: "amount", grain: "day", description: "金额汇总" }],
  null,
  2,
);

export function DataCatalogPage() {
  const [tab, setTab] = useState("releases");
  const [state, setState] = useState<DataState | null>(null);
  const [service, setService] = useState("");
  const [namespace, setNamespace] = useState("");
  const [published, setPublished] = useState<"all" | "true" | "false">("all");
  const [query, setQuery] = useState("");
  const [page, setPage] = useState(1);
  const [releases, setReleases] = useState<Page<ReleaseSummary>>({ items: [], total: 0, page: 1, pageSize: 20 });
  const [loading, setLoading] = useState(true);
  const [detailOpen, setDetailOpen] = useState(false);
  const [detail, setDetail] = useState<{ release: ReleaseBody; authorized: { user: string; principalId: string; region: string; login: string }[] } | null>(null);
  const [editOpen, setEditOpen] = useState(false);
  const [editing, setEditing] = useState(false);
  const [formService, setFormService] = useState("");
  const [dataset, setDataset] = useState("");
  const [columns, setColumns] = useState("region,order_id,amount");
  const [metricsText, setMetricsText] = useState(defaultMetricJson);
  const [primaryKey, setPrimaryKey] = useState("");
  const [scopeColumn, setScopeColumn] = useState("");
  const [dataVersion, setDataVersion] = useState("");
  const [upstreams, setUpstreams] = useState("");
  const [commentsText, setCommentsText] = useState("{}");
  const [publishedEdit, setPublishedEdit] = useState(false);
  const [editVersion, setEditVersion] = useState(0);
  const [saving, setSaving] = useState(false);

  const [metricQuery, setMetricQuery] = useState("");
  const [metricDataset, setMetricDataset] = useState("");
  const [metricPage, setMetricPage] = useState(1);
  const [metrics, setMetrics] = useState<Page<MetricRow>>({ items: [], total: 0, page: 1, pageSize: 20 });
  const [metricLoading, setMetricLoading] = useState(false);

  const loadState = useCallback(async () => {
    try {
      setState(await api<DataState>("/api/data/state"));
    } catch {
      /* ignore */
    }
  }, []);

  const loadReleases = useCallback(async () => {
    setLoading(true);
    try {
      const params = new URLSearchParams({ page: String(page), pageSize: "20" });
      if (service) params.set("service", service);
      if (namespace.trim()) params.set("namespace", namespace.trim());
      if (query.trim()) params.set("q", query.trim());
      if (published !== "all") params.set("published", published);
      setReleases(await api<Page<ReleaseSummary>>(`/api/data/releases?${params.toString()}`));
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载数据集失败");
    } finally {
      setLoading(false);
    }
  }, [page, service, namespace, query, published]);

  const loadMetrics = useCallback(async () => {
    setMetricLoading(true);
    try {
      const params = new URLSearchParams({ page: String(metricPage), pageSize: "20" });
      if (service) params.set("service", service);
      if (metricDataset.trim()) params.set("dataset", metricDataset.trim());
      if (metricQuery.trim()) params.set("q", metricQuery.trim());
      setMetrics(await api<Page<MetricRow>>(`/api/data/metrics/catalog?${params.toString()}`));
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载指标目录失败");
    } finally {
      setMetricLoading(false);
    }
  }, [service, metricDataset, metricQuery, metricPage]);

  useEffect(() => {
    void loadState();
  }, [loadState]);
  useEffect(() => {
    void loadReleases();
  }, [loadReleases]);
  useEffect(() => {
    if (tab === "metrics") void loadMetrics();
  }, [tab, loadMetrics]);

  const sources = Object.keys(state?.sources ?? {});

  function openCreate() {
    setEditing(false);
    setEditVersion(0);
    setFormService(service || sources[0] || "");
    setDataset("");
    setColumns("region,order_id,amount");
    setMetricsText(defaultMetricJson);
    setPrimaryKey("");
    setScopeColumn("");
    setDataVersion("");
    setUpstreams("");
    setCommentsText("{}");
    setPublishedEdit(false);
    setEditOpen(true);
  }

  function openEdit(release: ReleaseBody) {
    setEditing(true);
    setEditVersion(release.version);
    setFormService(release.service);
    setDataset(release.dataset);
    setColumns(release.columns.join(","));
    setMetricsText(JSON.stringify(release.metrics, null, 2));
    setPrimaryKey(release.primaryKey ?? "");
    setScopeColumn(release.scopeColumn ?? "");
    setDataVersion(release.dataVersion ?? "");
    setUpstreams((release.upstreams ?? []).join(","));
    setCommentsText(JSON.stringify(release.comments ?? {}, null, 2));
    setPublishedEdit(release.published);
    setEditOpen(true);
  }

  async function openDetail(serviceName: string, datasetName: string) {
    try {
      const payload = await api<{ release: ReleaseBody; authorized: { user: string; principalId: string; region: string; login: string }[] }>(
        `/api/data/releases/${encodeURIComponent(serviceName)}/detail?dataset=${encodeURIComponent(datasetName)}`,
      );
      setDetail(payload);
      setDetailOpen(true);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载详情失败");
    }
  }

  async function saveRelease() {
    if (saving) return;
    const ds = dataset.trim();
    if (!/^[A-Za-z_][A-Za-z0-9_]*\.[A-Za-z_][A-Za-z0-9_]*$/.test(ds)) {
      toast.error("数据集名称需为 命名空间.表名，例如 demo.orders");
      return;
    }
    const [ns, tbl] = ds.split(".");
    let parsedMetrics: ReleaseBody["metrics"];
    let parsedComments: Record<string, string>;
    try {
      parsedMetrics = JSON.parse(metricsText || "[]");
      parsedComments = JSON.parse(commentsText || "{}");
    } catch {
      toast.error("指标或字段注释不是合法 JSON");
      return;
    }
    const cols = columns.split(",").map((c) => c.trim()).filter(Boolean);
    if (!cols.length) {
      toast.error("至少填写一个发布字段");
      return;
    }
    setSaving(true);
    try {
      const body: ReleaseBody = {
        service: formService,
        dataset: ds,
        namespace: ns,
        table: tbl,
        columns: cols,
        metric: null,
        amount: null,
        version: editVersion,
        published: publishedEdit,
        metrics: parsedMetrics,
        primaryKey: primaryKey.trim() || null,
        dataVersion: dataVersion.trim() || null,
        upstreams: upstreams.split(",").map((u) => u.trim()).filter(Boolean),
        comments: parsedComments,
        scopeColumn: scopeColumn.trim() || null,
      };
      await api(`/api/data/releases/${encodeURIComponent(formService)}`, { method: "PUT", body });
      toast.success(publishedEdit ? "数据集已发布" : "数据集已保存为停发状态");
      setEditOpen(false);
      await loadReleases();
      await loadState();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "保存失败");
    } finally {
      setSaving(false);
    }
  }

  async function togglePublish(serviceName: string, datasetName: string) {
    try {
      const payload = await api<{ release: ReleaseBody }>(
        `/api/data/releases/${encodeURIComponent(serviceName)}/detail?dataset=${encodeURIComponent(datasetName)}`,
      );
      const release = payload.release;
      await api(`/api/data/releases/${encodeURIComponent(serviceName)}`, {
        method: "PUT",
        body: { ...release, published: !release.published },
      });
      toast.success(release.published ? "已停发数据集，并撤销受影响授权" : "数据集已发布");
      setDetailOpen(false);
      await loadReleases();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "操作失败");
    }
  }

  const totalPages = Math.max(1, Math.ceil(releases.total / releases.pageSize));
  const metricPages = Math.max(1, Math.ceil(metrics.total / metrics.pageSize));

  return (
    <PageContainer>
      <PageHeader
        title="目录与指标"
        description="发布数据集与指标口径，配置字段授权白名单、行级隔离列和续页主键；发布版本变化会撤销受影响授权并重新校验。"
        actions={
          <>
            <Button variant="outline" size="sm" onClick={() => void (tab === "metrics" ? loadMetrics() : loadReleases())}>
              <RefreshCw className="size-3.5" /> 刷新
            </Button>
            <Button size="sm" disabled={sources.length === 0} onClick={openCreate}>
              <Plus className="size-3.5" /> 新建数据集
            </Button>
          </>
        }
      />
      <Tabs value={tab} onValueChange={setTab}>
        <TabsList>
          <TabsTrigger value="releases"><LibraryBig className="mr-1 size-3.5" /> 数据集发布</TabsTrigger>
          <TabsTrigger value="metrics">指标目录</TabsTrigger>
        </TabsList>
        <TabsContent value="releases">
          <SectionCard
            title="数据集目录"
            description="只展示按可见元数据检索的结果；未授权用户无法通过搜索命中隐藏字段或指标。"
            actions={
              <div className="flex flex-wrap items-center gap-2">
                <Select value={service || "ALL"} onValueChange={(v) => { setService(v === "ALL" ? "" : v); setPage(1); }}>
                  <SelectTrigger className="w-32"><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value="ALL">全部数据源</SelectItem>
                    {sources.map((s) => <SelectItem key={s} value={s}>{s}</SelectItem>)}
                  </SelectContent>
                </Select>
                <Input className="w-32" value={namespace} onChange={(e) => { setNamespace(e.target.value); setPage(1); }} placeholder="命名空间" />
                <Select value={published} onValueChange={(v) => { setPublished(v as typeof published); setPage(1); }}>
                  <SelectTrigger className="w-28"><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value="all">全部状态</SelectItem>
                    <SelectItem value="true">已发布</SelectItem>
                    <SelectItem value="false">已停发</SelectItem>
                  </SelectContent>
                </Select>
                <div className="relative">
                  <Search className="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-muted-foreground" />
                  <Input className="w-48 pl-8" value={query} onChange={(e) => { setQuery(e.target.value); setPage(1); }} placeholder="搜索数据集或指标" />
                </div>
              </div>
            }
          >
            {loading ? (
              <LoadingBlock />
            ) : releases.items.length === 0 ? (
              <EmptyState icon={LibraryBig} title="还没有已发布数据集" description={sources.length === 0 ? "请先在「数据源管理」登记数据库连接。" : "点击「新建数据集」发布表和指标口径。"} />
            ) : (
              <>
                <div className="overflow-hidden rounded-md border border-border">
                  <Table>
                    <TableHeader>
                      <TableRow>
                        <TableHead>数据集</TableHead>
                        <TableHead>数据源 / 表</TableHead>
                        <TableHead>字段 / 指标</TableHead>
                        <TableHead>主键 / 批次</TableHead>
                        <TableHead>版本</TableHead>
                        <TableHead>状态</TableHead>
                        <TableHead className="text-right">操作</TableHead>
                      </TableRow>
                    </TableHeader>
                    <TableBody>
                      {releases.items.map((r) => (
                        <TableRow key={`${r.service}/${r.dataset}`}>
                          <TableCell>
                            <button type="button" className="font-mono text-xs font-medium text-left hover:text-primary hover:underline" onClick={() => void openDetail(r.service, r.dataset)}>
                              {r.dataset}
                            </button>
                            {r.scopeColumn ? <div className="text-[10px] text-muted-foreground">隔离列：{r.scopeColumn}</div> : null}
                          </TableCell>
                          <TableCell>
                            <div className="font-mono text-[11px]">{r.service}</div>
                            <div className="text-[10px] text-muted-foreground">{r.namespace}.{r.table}</div>
                          </TableCell>
                          <TableCell><span className="text-xs">{r.columnCount}</span> 列 · <span className="text-xs">{r.metricCount}</span> 指标</TableCell>
                          <TableCell className="font-mono text-[11px]">
                            <div>{r.primaryKey || "—"}</div>
                            <div className="text-[10px] text-muted-foreground">{r.dataVersion || "无批次"}</div>
                          </TableCell>
                          <TableCell>v{r.version}</TableCell>
                          <TableCell><StatusBadge value={r.published ? "PUBLISHED" : "DRAFT"} /></TableCell>
                          <TableCell>
                            <div className="flex justify-end gap-1">
                              <Button variant="ghost" size="icon-sm" title="查看详情" onClick={() => void openDetail(r.service, r.dataset)}>
                                <Search className="size-3.5" />
                              </Button>
                              <Button variant="ghost" size="icon-sm" title="编辑并发布" onClick={async () => {
                                const payload = await api<{ release: ReleaseBody }>(`/api/data/releases/${encodeURIComponent(r.service)}/detail?dataset=${encodeURIComponent(r.dataset)}`);
                                openEdit(payload.release);
                              }}>
                                <Settings2 className="size-3.5" />
                              </Button>
                            </div>
                          </TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>
                </div>
                <div className="mt-3 flex items-center justify-between text-[11px] text-muted-foreground">
                  <span>共 {releases.total} 条 · 第 {releases.page} / {totalPages} 页</span>
                  <div className="flex gap-2">
                    <Button variant="outline" size="sm" disabled={releases.page <= 1} onClick={() => setPage((p) => p - 1)}>上一页</Button>
                    <Button variant="outline" size="sm" disabled={releases.page >= totalPages} onClick={() => setPage((p) => p + 1)}>下一页</Button>
                  </div>
                </div>
              </>
            )}
          </SectionCard>
        </TabsContent>
        <TabsContent value="metrics">
          <SectionCard
            title="全局指标目录"
            description="跨数据源检索已发布指标口径，确认定义与数据完整水位。"
            actions={
              <div className="flex flex-wrap items-center gap-2">
                <Select value={service || "ALL"} onValueChange={(v) => { setService(v === "ALL" ? "" : v); setMetricPage(1); }}>
                  <SelectTrigger className="w-32"><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value="ALL">全部数据源</SelectItem>
                    {sources.map((s) => <SelectItem key={s} value={s}>{s}</SelectItem>)}
                  </SelectContent>
                </Select>
                <Input className="w-40" value={metricDataset} onChange={(e) => { setMetricDataset(e.target.value); setMetricPage(1); }} placeholder="数据集" />
                <Input className="w-44" value={metricQuery} onChange={(e) => { setMetricQuery(e.target.value); setMetricPage(1); }} placeholder="搜索指标名称或字段" />
              </div>
            }
          >
            {metricLoading ? (
              <LoadingBlock />
            ) : metrics.items.length === 0 ? (
              <EmptyState title="没有匹配的指标" />
            ) : (
              <>
                <div className="overflow-hidden rounded-md border border-border">
                  <Table>
                    <TableHeader>
                      <TableRow>
                        <TableHead>指标</TableHead>
                        <TableHead>数据集</TableHead>
                        <TableHead>口径</TableHead>
                        <TableHead>时间粒度 / 水位</TableHead>
                        <TableHead>说明</TableHead>
                      </TableRow>
                    </TableHeader>
                    <TableBody>
                      {metrics.items.map((m) => (
                        <TableRow key={`${m.service}/${m.dataset}/${m.id}`}>
                          <TableCell>
                            <div className="font-mono text-xs font-medium">{m.id}</div>
                            <div className="text-[10px] text-muted-foreground">{m.name}</div>
                          </TableCell>
                          <TableCell className="font-mono text-[11px]">{m.service} · {m.dataset}</TableCell>
                          <TableCell className="font-mono text-[11px]">{m.function}({m.field}{m.denominator ? ` / ${m.denominator}` : ""})</TableCell>
                          <TableCell>
                            <div>{m.grain}</div>
                            <div className="text-[10px] text-muted-foreground">{m.completeThrough || "水位未知"}</div>
                          </TableCell>
                          <TableCell className="max-w-64 text-muted-foreground">{m.description || "—"}</TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>
                </div>
                <div className="mt-3 flex items-center justify-between text-[11px] text-muted-foreground">
                  <span>共 {metrics.total} 条指标 · 第 {metrics.page} / {metricPages} 页（{formatNumber(metrics.total)} 项）</span>
                  <div className="flex gap-2">
                    <Button variant="outline" size="sm" disabled={metrics.page <= 1} onClick={() => setMetricPage((p) => p - 1)}>上一页</Button>
                    <Button variant="outline" size="sm" disabled={metrics.page >= metricPages} onClick={() => setMetricPage((p) => p + 1)}>下一页</Button>
                  </div>
                </div>
              </>
            )}
          </SectionCard>
        </TabsContent>
      </Tabs>

      <Dialog open={detailOpen} onOpenChange={setDetailOpen}>
        <DialogContent className="max-w-2xl">
          <DialogHeader>
            <DialogTitle>{detail?.release.dataset ?? "数据集详情"}</DialogTitle>
            <DialogDescription>
              数据源 {detail?.release.service} · 版本 v{detail?.release.version} · {detail?.release.published ? "已发布" : "已停发"}
            </DialogDescription>
          </DialogHeader>
          <div className="max-h-[64vh] space-y-3 overflow-y-auto border-y border-border px-5 py-4">
            {detail ? (
              <>
                <div className="grid gap-2 text-xs sm:grid-cols-2">
                  <Info label="表" value={`${detail.release.namespace}.${detail.release.table}`} />
                  <Info label="隔离列" value={detail.release.scopeColumn || "无"} />
                  <Info label="主键" value={detail.release.primaryKey || "未登记"} />
                  <Info label="数据批次" value={detail.release.dataVersion || "未登记"} />
                </div>
                <div>
                  <div className="mb-1.5 text-xs font-semibold">已授权主体</div>
                  {detail.authorized.length === 0 ? (
                    <p className="text-xs text-muted-foreground">尚未授权给任何主体绑定。</p>
                  ) : (
                    <div className="divide-y divide-border rounded-md border border-border text-xs">
                      {detail.authorized.map((a, idx) => (
                        <div key={`${a.user}-${idx}`} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2">
                          <span className="font-mono">{a.user}</span>
                          <span className="text-[11px] text-muted-foreground">主体 {a.principalId} · 区域 {a.region} · 登录名 {a.login}</span>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
                <div>
                  <div className="mb-1.5 text-xs font-semibold">发布定义</div>
                  <JsonBlock value={detail.release} />
                </div>
              </>
            ) : null}
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setDetailOpen(false)}>关闭</Button>
            {detail ? (
              <>
                <Button variant="outline" size="sm" onClick={() => { setDetailOpen(false); openEdit(detail.release); }}>编辑</Button>
                <Button size="sm" onClick={() => void togglePublish(detail.release.service, detail.release.dataset)}>
                  {detail.release.published ? "停发数据集" : "发布数据集"}
                </Button>
              </>
            ) : null}
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={editOpen} onOpenChange={setEditOpen}>
        <DialogContent className="max-w-2xl">
          <DialogHeader>
            <DialogTitle>{editing ? `编辑数据集 · ${dataset}` : "新建数据集发布"}</DialogTitle>
            <DialogDescription>发布定义不可变计数：修改列、指标或隔离列会撤销受影响授权并递增版本，需要重新绑定。</DialogDescription>
          </DialogHeader>
          <div className="max-h-[64vh] space-y-3 overflow-y-auto border-y border-border px-5 py-4">
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="数据源">
                <Select value={formService} onValueChange={setFormService} disabled={editing}>
                  <SelectTrigger><SelectValue placeholder="选择数据源" /></SelectTrigger>
                  <SelectContent>
                    {sources.map((s) => <SelectItem key={s} value={s}>{s}</SelectItem>)}
                  </SelectContent>
                </Select>
              </Field>
              <Field label="数据集" hint="格式：命名空间.表名，例如 demo.orders。">
                <Input value={dataset} disabled={editing} onChange={(e) => setDataset(e.target.value)} placeholder="demo.orders" />
              </Field>
            </div>
            <Field label="发布字段（逗号分隔）">
              <Input value={columns} onChange={(e) => setColumns(e.target.value)} placeholder="region,order_id,amount" />
            </Field>
            <div className="grid gap-3 sm:grid-cols-3">
              <Field label="主键字段（可选）"><Input value={primaryKey} onChange={(e) => setPrimaryKey(e.target.value)} placeholder="order_id" /></Field>
              <Field label="隔离列（可选）"><Input value={scopeColumn} onChange={(e) => setScopeColumn(e.target.value)} placeholder="region" /></Field>
              <Field label="不可变批次字段（可选）"><Input value={dataVersion} onChange={(e) => setDataVersion(e.target.value)} placeholder="batch_id" /></Field>
            </div>
            <Field label="同源上游数据集（逗号分隔，可选）">
              <Input value={upstreams} onChange={(e) => setUpstreams(e.target.value)} placeholder="demo.raw_orders" />
            </Field>
            <Field label="指标定义（JSON 数组）" hint="每项包含 id、name、function、field、grain，可选 denominator、unit、dateField、timeZone、currency。">
              <Textarea rows={7} className="font-mono text-[11px]" value={metricsText} onChange={(e) => setMetricsText(e.target.value)} />
            </Field>
            <Field label="字段注释（JSON 对象，可选）">
              <Textarea rows={2} className="font-mono text-[11px]" value={commentsText} onChange={(e) => setCommentsText(e.target.value)} />
            </Field>
            <div className="flex items-center justify-between rounded-md border border-border bg-muted/30 px-3 py-2">
              <div>
                <div className="text-xs font-medium">发布数据集</div>
                <div className="text-[11px] text-muted-foreground">关闭后保存为停发状态，外部 MCP 查询不可见。</div>
              </div>
              <Switch checked={publishedEdit} onCheckedChange={setPublishedEdit} aria-label="发布数据集" />
            </div>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setEditOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving || !formService} onClick={() => void saveRelease()}>{saving ? "正在保存…" : "保存数据集"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}

function Info({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-md border border-border bg-muted/25 px-3 py-2">
      <div className="text-[10px] text-muted-foreground">{label}</div>
      <div className="mt-0.5 break-all font-mono text-[11px]">{value}</div>
    </div>
  );
}
