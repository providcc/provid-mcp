import { useCallback, useEffect, useMemo, useState } from "react";
import { Activity, AlertTriangle, RefreshCw, RotateCcw, Search } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, JsonBlock, StatusBadge } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import { formatDate, formatDuration, relativeTime } from "@/lib/format";
import type { ExecutionRecord } from "@/types";

const statusFilters = [
  { value: "all", label: "全部" },
  { value: "SUCCESS", label: "成功" },
  { value: "WAITING_APPROVAL", label: "待审批" },
  { value: "WAITING_CALLBACK", label: "待回调" },
  { value: "FAILED", label: "失败" },
  { value: "RECONCILE", label: "待核对" },
];

const stepStatusLabel: Record<string, string> = { success: "成功", failed: "失败", running: "运行中", skipped: "跳过" };
const stepTone: Record<string, string> = {
  success: "bg-[var(--success)]",
  failed: "bg-destructive",
  running: "bg-[var(--info)]",
  skipped: "bg-muted-foreground/50",
};

export function ExecutionsPage() {
  const [items, setItems] = useState<ExecutionRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [status, setStatus] = useState("all");
  const [query, setQuery] = useState("");
  const [detail, setDetail] = useState<ExecutionRecord | null>(null);
  const [detailOpen, setDetailOpen] = useState(false);
  const [replaying, setReplaying] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      setItems(await api<ExecutionRecord[]>("/api/action/executions"));
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载执行记录失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  async function openDetail(id: string) {
    try {
      const record = await api<ExecutionRecord>(`/api/action/executions/${id}`);
      setDetail(record);
      setDetailOpen(true);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载执行详情失败");
    }
  }

  async function replay() {
    if (!detail || replaying) return;
    setReplaying(true);
    try {
      const result = await api<ExecutionRecord>(`/api/action/executions/${detail.id}/replay`, { method: "POST" });
      setDetail(result);
      toast.success("已重新生成预演记录，未执行正式写入");
      await load();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "重新预演失败");
    } finally {
      setReplaying(false);
    }
  }

  const counts = useMemo(() => {
    const m: Record<string, number> = { all: items.length };
    for (const i of items) m[i.status] = (m[i.status] ?? 0) + 1;
    return m;
  }, [items]);

  const visible = items.filter((e) => {
    if (status !== "all" && e.status !== status) return false;
    const q = query.trim().toLowerCase();
    if (!q) return true;
    return [e.id, e.flowName, e.subject, e.traceId, e.idempotencyKey].some((v) => (v ?? "").toLowerCase().includes(q));
  });

  return (
    <PageContainer>
      <PageHeader
        title="执行记录"
        description="查看流程调用、审批挂起与恢复、节点副作用和待核对状态。正式写入禁止直接重放；异常结果需人工核对。"
        actions={
          <Button variant="outline" size="sm" onClick={() => void load()}>
            <RefreshCw className="size-3.5" /> 刷新
          </Button>
        }
      />
      <SectionCard
        title="执行流水"
        description="展示最近 200 条执行记录，包含控制台预演与 MCP 调用。"
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <div className="flex rounded-md border border-border bg-secondary p-0.5">
              {statusFilters.map((f) => (
                <button key={f.value} type="button" onClick={() => setStatus(f.value)}
                  className={`rounded-sm px-2 py-1 text-[11px] font-medium transition-colors ${status === f.value ? "bg-card text-foreground shadow-xs" : "text-muted-foreground"}`}>
                  {f.label}{counts[f.value] ? ` ${counts[f.value]}` : ""}
                </button>
              ))}
            </div>
            <div className="relative">
              <Search className="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-muted-foreground" />
              <Input className="w-48 pl-8" value={query} onChange={(e) => setQuery(e.target.value)} placeholder="追踪号、主体、执行号" />
            </div>
          </div>
        }
      >
        {loading ? (
          <LoadingBlock />
        ) : visible.length === 0 ? (
          <EmptyState icon={Activity} title="没有执行记录" description="通过 MCP 或流程编辑器预演/运行流程后，这里会记录执行状态与节点追踪。" />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>执行编号</TableHead>
                  <TableHead>流程</TableHead>
                  <TableHead>触发来源 / 主体</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead>耗时</TableHead>
                  <TableHead>开始时间</TableHead>
                  <TableHead className="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {visible.map((e) => (
                  <TableRow key={e.id}>
                    <TableCell>
                      <div className="font-mono text-[10px] font-medium">{e.id}</div>
                      {e.dryRun ? <span className="text-[10px] text-muted-foreground">预演</span> : null}
                    </TableCell>
                    <TableCell>
                      <div className="text-xs font-medium">{e.flowName}</div>
                      <div className="font-mono text-[10px] text-muted-foreground">{e.flowId}</div>
                    </TableCell>
                    <TableCell>
                      <div className="text-[11px]">{e.triggerSource}</div>
                      <div className="text-[10px] text-muted-foreground">{e.subject || "—"}</div>
                    </TableCell>
                    <TableCell><StatusBadge value={e.status} /></TableCell>
                    <TableCell className="text-[11px]">{formatDuration(e.durationMs)}</TableCell>
                    <TableCell>
                      <div className="text-[11px]" title={formatDate(e.createdAt)}>{relativeTime(e.createdAt)}</div>
                      {e.finishedAt ? <div className="text-[10px] text-muted-foreground">结束 {formatDate(e.finishedAt)}</div> : null}
                    </TableCell>
                    <TableCell>
                      <div className="flex justify-end">
                        <Button variant="outline" size="sm" onClick={() => void openDetail(e.id)}>查看</Button>
                      </div>
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </div>
        )}
      </SectionCard>

      <Dialog open={detailOpen} onOpenChange={setDetailOpen}>
        <DialogContent className="max-w-3xl">
          <DialogHeader>
            <DialogTitle>执行详情 · {detail?.flowName}</DialogTitle>
            <DialogDescription>
              <span className="font-mono">{detail?.id}</span> · {detail?.subject || "控制台"}
            </DialogDescription>
          </DialogHeader>
          <div className="max-h-[66vh] space-y-3 overflow-y-auto border-y border-border px-5 py-4">
            {detail ? (
              <>
                <div className="flex flex-wrap items-center gap-2">
                  <StatusBadge value={detail.status} />
                  {detail.dryRun ? <span className="rounded border border-border px-1.5 py-0.5 text-[10px] text-muted-foreground">仅预演</span> : null}
                  <span className="text-xs text-muted-foreground">耗时 {formatDuration(detail.durationMs)}</span>
                  <span className="text-xs text-muted-foreground">触发 {detail.triggerSource}</span>
                </div>
                {detail.status === "RECONCILE" ? (
                  <div role="alert" className="flex items-start gap-2 rounded-md border border-destructive/30 bg-destructive/8 px-3 py-2.5 text-xs text-destructive">
                    <AlertTriangle className="mt-0.5 size-4 shrink-0" />
                    <div>
                      写入结果待核对。请按幂等键、节点记录与下游凭证核对业务结果，禁止直接重放正式写入。
                    </div>
                  </div>
                ) : null}
                {detail.status === "WAITING_CALLBACK" ? (
                  <div role="status" className="flex items-start gap-2 rounded-md border border-[var(--warning)]/30 bg-[var(--warning-soft)]/40 px-3 py-2.5 text-xs text-[var(--warning)]">
                    <AlertTriangle className="mt-0.5 size-4 shrink-0" />
                    <div>
                      执行已挂起等待外部回调。回调令牌仅在发起运行时的一次性回执中展示；过期或伪造令牌会被拒绝。
                    </div>
                  </div>
                ) : null}
                {detail.error ? (
                  <p className="rounded-md border border-destructive/25 bg-destructive/8 px-3 py-2 text-xs text-destructive">{detail.error}</p>
                ) : null}
                <div className="grid gap-2 text-xs sm:grid-cols-2">
                  <Info label="业务主体" value={detail.subject ?? "—"} />
                  <Info label="流程版本" value={detail.flowVersion ?? "—"} mono />
                  <Info label="幂等键 / 操作号" value={detail.idempotencyKey ?? "—"} mono />
                  <Info label="追踪号" value={detail.traceId ?? "—"} mono />
                  <Info label="开始时间" value={formatDate(detail.createdAt)} />
                  <Info label="结束时间" value={formatDate(detail.finishedAt)} />
                </div>
                {(detail.effects ?? []).length > 0 ? (
                  <div>
                    <div className="mb-1.5 text-xs font-semibold">外部副作用记录</div>
                    <div className="space-y-1">
                      {detail.effects!.map((eff) => (
                        <div key={eff.node_id} className="flex items-center gap-2 rounded-md border border-border bg-muted/25 px-3 py-1.5 text-[11px]">
                          <span className="font-mono">{eff.node_id}</span>
                          <span className="text-muted-foreground">
                            {eff.state === "CONFIRMED" ? "已确认" : eff.state === "STARTED" ? "已发起，待确认" : eff.state}
                          </span>
                        </div>
                      ))}
                    </div>
                  </div>
                ) : null}
                <div>
                  <div className="mb-1.5 text-xs font-semibold">节点追踪</div>
                  {(detail.steps ?? []).length === 0 ? (
                    <p className="text-xs text-muted-foreground">该执行尚未记录节点输出。</p>
                  ) : (
                    <div className="space-y-2">
                      {detail.steps!.map((step, idx) => {
                        const maxDuration = Math.max(...detail.steps!.map((s) => s.durationMs ?? 0), 1);
                        const width = Math.max(8, Math.round(((step.durationMs ?? 0) / maxDuration) * 100));
                        return (
                          <div key={`${step.nodeId}-${idx}`} className="rounded-md border border-border bg-card p-2.5">
                            <div className="flex flex-wrap items-center gap-2 text-xs">
                              <span className={`size-2 rounded-full ${stepTone[step.status] ?? "bg-muted-foreground"}`} />
                              <span className="font-medium">{step.nodeName}</span>
                              <span className="rounded border border-border px-1 py-0.5 text-[10px] text-muted-foreground">{step.category}</span>
                              <span className="ml-auto text-[10px] text-muted-foreground">
                                {stepStatusLabel[step.status] ?? step.status} · {formatDuration(step.durationMs)}
                              </span>
                            </div>
                            <div className="mt-1.5 h-1 overflow-hidden rounded bg-muted">
                              <div className={`h-full rounded ${stepTone[step.status] ?? "bg-muted-foreground"}`} style={{ width: `${width}%` }} />
                            </div>
                            {step.error ? <p className="mt-1.5 text-[11px] text-destructive">{step.error}</p> : null}
                            {step.output !== undefined ? <JsonBlock value={step.output} className="mt-2 max-h-40" /> : null}
                          </div>
                        );
                      })}
                    </div>
                  )}
                </div>
                <div className="grid gap-3 lg:grid-cols-2">
                  <div>
                    <div className="mb-1.5 text-xs font-semibold">输入快照</div>
                    <JsonBlock value={detail.input} className="max-h-44" />
                  </div>
                  <div>
                    <div className="mb-1.5 text-xs font-semibold">最终输出</div>
                    <JsonBlock value={detail.output} className="max-h-44" />
                  </div>
                </div>
                {detail.approvalId ? (
                  <div className="rounded-md border border-border bg-muted/25 px-3 py-2 text-xs">
                    关联审批单：<span className="font-mono text-[11px]">{detail.approvalId}</span>（{detail.approval?.status ?? "—"}）
                  </div>
                ) : null}
              </>
            ) : null}
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setDetailOpen(false)}>关闭</Button>
            {detail?.dryRun ? (
              <Button size="sm" disabled={replaying} onClick={() => void replay()}>
                <RotateCcw className="size-3.5" /> {replaying ? "预演中…" : "重新预演"}
              </Button>
            ) : (
              <Button size="sm" disabled title="正式写入禁止直接重放">
                <RotateCcw className="size-3.5" /> 正式写入禁止直接重放
              </Button>
            )}
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}

function Info({ label, value, mono }: { label: string; value: string; mono?: boolean }) {
  return (
    <div className="rounded-md border border-border bg-muted/25 px-3 py-2">
      <div className="text-[10px] text-muted-foreground">{label}</div>
      <div className={`mt-0.5 break-all text-[11px] ${mono ? "font-mono" : ""}`}>{value}</div>
    </div>
  );
}
