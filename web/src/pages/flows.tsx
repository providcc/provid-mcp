import { useCallback, useEffect, useMemo, useState } from "react";
import { Clock3, Globe, Plug, Plus, RefreshCw, Search, Trash2, Workflow, Braces } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, StatCard, LoadingBlock, EmptyState, Field, StatusBadge } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { Badge } from "@/components/ui/badge";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import { formatDate, relativeTime } from "@/lib/format";
import { useRouter } from "@/lib/router";
import type { FlowRecord, RiskTier } from "@/types";

const riskLabel: Record<RiskTier, string> = { safe_write: "低风险写入", guarded_write: "条件审批", high_risk: "强制审批" };
const riskVariant: Record<RiskTier, "success" | "warning" | "destructive"> = { safe_write: "success", guarded_write: "warning", high_risk: "destructive" };

export function FlowsPage({ onChanged }: { onChanged: () => void }) {
  const { navigate } = useRouter();
  const [flows, setFlows] = useState<FlowRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [filter, setFilter] = useState<"all" | "published" | "draft" | "mcp">("all");
  const [query, setQuery] = useState("");
  const [createOpen, setCreateOpen] = useState(false);
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [template, setTemplate] = useState("action-write");
  const [riskTier, setRiskTier] = useState<RiskTier>("guarded_write");
  const [mcpEnabled, setMcpEnabled] = useState(true);
  const [saving, setSaving] = useState(false);
  const [busyId, setBusyId] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      setFlows(await api<FlowRecord[]>("/api/action/flows"));
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载流程失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const counts = useMemo(
    () => ({
      published: flows.filter((f) => f.status === "PUBLISHED").length,
      draft: flows.filter((f) => f.status === "DRAFT").length,
      mcp: flows.filter((f) => f.mcpEnabled && f.status === "PUBLISHED").length,
    }),
    [flows],
  );

  const visible = useMemo(() => {
    const q = query.trim().toLowerCase();
    return flows.filter((f) => {
      if (filter === "published" && f.status !== "PUBLISHED") return false;
      if (filter === "draft" && f.status !== "DRAFT") return false;
      if (filter === "mcp" && (!f.mcpEnabled || f.status !== "PUBLISHED")) return false;
      if (!q) return true;
      return (
        f.name.toLowerCase().includes(q) ||
        f.description.toLowerCase().includes(q) ||
        f.toolName.toLowerCase().includes(q) ||
        (f.dsl.tags ?? []).some((t) => t.toLowerCase().includes(q))
      );
    });
  }, [flows, query, filter]);

  async function createFlow() {
    if (saving) return;
    if (name.trim().length < 2) {
      toast.error("流程名称需为 2–80 个字符");
      return;
    }
    setSaving(true);
    try {
      const record = await api<FlowRecord>("/api/action/flows", {
        method: "POST",
        body: { name: name.trim(), description: description.trim(), template, mcpEnabled, riskTier },
      });
      toast.success(`「${record.name}」已保存为草稿`);
      setCreateOpen(false);
      setName("");
      setDescription("");
      await load();
      onChanged();
      navigate(`/studio/${record.id}`);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "创建失败");
    } finally {
      setSaving(false);
    }
  }

  async function publish(flow: FlowRecord) {
    setBusyId(flow.id);
    try {
      const updated = await api<FlowRecord>(`/api/action/flows/${flow.id}`, {
        method: "PUT",
        body: { status: flow.status === "PUBLISHED" ? "DRAFT" : "PUBLISHED" },
      });
      toast.success(updated.status === "PUBLISHED" ? "流程已发布并通过策略校验" : "流程已撤回为草稿，对外调用关闭");
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "发布校验未通过");
    } finally {
      setBusyId(null);
    }
  }

  async function remove(flow: FlowRecord) {
    if (!window.confirm(`确认删除流程「${flow.name}」？此操作不可恢复。`)) return;
    try {
      await api(`/api/action/flows/${flow.id}`, { method: "DELETE" });
      toast.success("流程已删除");
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "删除失败");
    }
  }

  return (
    <PageContainer>
      <PageHeader
        title="流程管理"
        description="编排可审批的业务动作与系统集成流程；发布前校验图结构、风险审批要求、连接器支持范围与工具名唯一性。"
        actions={
          <>
            <Button variant="outline" size="sm" onClick={() => void load()}>
              <RefreshCw className="size-3.5" /> 刷新
            </Button>
            <Button size="sm" onClick={() => setCreateOpen(true)}>
              <Plus className="size-3.5" /> 新建流程
            </Button>
          </>
        }
      />
      <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard label="流程总数" value={flows.length} hint="包含草稿与已发布流程" icon={Workflow} />
        <StatCard label="已发布" value={counts.published} hint={`${counts.draft} 条草稿待发布`} icon={Globe} tone="success" />
        <StatCard label="已开放 MCP" value={counts.mcp} hint="发布且启用 MCP 工具名" icon={Plug} tone="info" />
        <StatCard label="访问类型" value={flows.filter((f) => f.dsl.nodes.some((n) => n.kind === "schedule")).length > 0 ? "MCP / 定时" : "MCP"} hint="统一通过 /mcp 触发现有动作" icon={Clock3} />
      </div>

      <SectionCard
        title="流程列表"
        description="点击「编辑」进入横向画布编排、预演与节点配置。"
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <div className="flex rounded-md border border-border bg-secondary p-0.5">
              {(
                [
                  ["all", `全部 ${flows.length}`],
                  ["published", `已发布 ${counts.published}`],
                  ["draft", `草稿 ${counts.draft}`],
                  ["mcp", `MCP ${counts.mcp}`],
                ] as const
              ).map(([value, label]) => (
                <button key={value} type="button" onClick={() => setFilter(value as typeof filter)}
                  className={`rounded-sm px-2 py-1 text-[11px] font-medium transition-colors ${filter === value ? "bg-card text-foreground shadow-xs" : "text-muted-foreground"}`}>
                  {label}
                </button>
              ))}
            </div>
            <div className="relative">
              <Search className="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-muted-foreground" />
              <Input className="w-48 pl-8" value={query} onChange={(e) => setQuery(e.target.value)} placeholder="搜索名称、工具名" />
            </div>
          </div>
        }
      >
        {loading ? (
          <LoadingBlock />
        ) : visible.length === 0 ? (
          <EmptyState icon={Workflow} title={flows.length === 0 ? "还没有业务流程" : "没有匹配的流程"} description="从空白画布或动作写入模板开始创建，发布后即可授权给业务主体通过 MCP 调用。" action={<Button size="sm" onClick={() => setCreateOpen(true)}><Plus className="size-3.5" />新建流程</Button>} />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>流程</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead>MCP 工具名</TableHead>
                  <TableHead>风险等级</TableHead>
                  <TableHead>调用 / 更新</TableHead>
                  <TableHead className="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {visible.map((f) => (
                  <TableRow key={f.id}>
                    <TableCell>
                      <div className="flex items-center gap-2">
                        <span className={`flex size-7 shrink-0 items-center justify-center rounded-md ${f.mcpEnabled ? "bg-primary/10 text-primary" : "bg-muted text-muted-foreground"}`}>
                          {f.dsl.nodes.some((n) => n.kind === "schedule") ? <Clock3 className="size-3.5" /> : f.mcpEnabled ? <Plug className="size-3.5" /> : <Braces className="size-3.5" />}
                        </span>
                        <div className="min-w-0">
                          <div className="truncate text-xs font-medium">{f.name}</div>
                          <div className="max-w-72 truncate text-[11px] text-muted-foreground">{f.description || f.id}</div>
                        </div>
                      </div>
                    </TableCell>
                    <TableCell><StatusBadge value={f.status} /></TableCell>
                    <TableCell>
                      {f.mcpEnabled ? <code className="rounded border border-border bg-muted/40 px-1.5 py-0.5 font-mono text-[10px]">{f.toolName}</code> : <span className="text-muted-foreground">未启用</span>}
                    </TableCell>
                    <TableCell>
                      <Badge variant={riskVariant[f.riskTier]}>{riskLabel[f.riskTier] ?? f.riskTier}</Badge>
                    </TableCell>
                    <TableCell>
                      <div className="text-[11px]">{f.calls ?? 0} 次调用</div>
                      <div className="text-[10px] text-muted-foreground" title={formatDate(f.updatedAt)}>更新于 {relativeTime(f.updatedAt)}</div>
                    </TableCell>
                    <TableCell>
                      <div className="flex justify-end gap-1">
                        <Button variant="outline" size="sm" onClick={() => navigate(`/studio/${f.id}`)}>编辑</Button>
                        <Button variant="outline" size="sm" disabled={busyId === f.id} onClick={() => void publish(f)}>
                          {f.status === "PUBLISHED" ? "撤回" : "发布"}
                        </Button>
                        <Button variant="ghost" size="icon-sm" title="删除流程" onClick={() => void remove(f)}>
                          <Trash2 className="size-3.5 text-destructive" />
                        </Button>
                      </div>
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </div>
        )}
      </SectionCard>

      <Dialog open={createOpen} onOpenChange={setCreateOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>新建业务流程</DialogTitle>
            <DialogDescription>从模板创建草稿，进入横向画布后可继续调整节点、连线与工具配置；发布前草稿不可被外部调用。</DialogDescription>
          </DialogHeader>
          <div className="space-y-3 border-y border-border px-5 py-4">
            <Field label="流程名称">
              <Input value={name} onChange={(e) => setName(e.target.value)} placeholder="例如 供应商主数据复核" maxLength={80} />
            </Field>
            <Field label="流程说明">
              <Textarea rows={2} value={description} onChange={(e) => setDescription(e.target.value)} placeholder="说明该动作的业务用途（可选）" />
            </Field>
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="初始模板">
                <Select value={template} onValueChange={setTemplate}>
                  <SelectTrigger><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value="action-write">动作写入（含审批入口）</SelectItem>
                    <SelectItem value="blank">空白流程</SelectItem>
                    <SelectItem value="etl-doris">ETL 同步到 Doris</SelectItem>
                  </SelectContent>
                </Select>
              </Field>
              <Field label="风险等级">
                <Select value={riskTier} onValueChange={(v) => setRiskTier(v as RiskTier)}>
                  <SelectTrigger><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value="safe_write">低风险写入</SelectItem>
                    <SelectItem value="guarded_write">条件审批</SelectItem>
                    <SelectItem value="high_risk">强制审批</SelectItem>
                  </SelectContent>
                </Select>
              </Field>
            </div>
            <div className="flex items-center justify-between rounded-md border border-border bg-muted/30 px-3 py-2">
              <div>
                <div className="text-xs font-medium">启用 MCP 暴露</div>
                <div className="text-[11px] text-muted-foreground">发布后生成唯一工具名，供获授权主体通过 /mcp 发现和调用。</div>
              </div>
              <Switch checked={mcpEnabled} onCheckedChange={setMcpEnabled} aria-label="启用 MCP 暴露" />
            </div>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setCreateOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving} onClick={() => void createFlow()}>{saving ? "正在创建…" : "创建并进入编排"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}
