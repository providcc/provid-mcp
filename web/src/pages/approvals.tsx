import { useCallback, useEffect, useState } from "react";
import { CheckCircle2, ClipboardCheck, RefreshCw, Search, XCircle } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, JsonBlock, StatusBadge } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Badge } from "@/components/ui/badge";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import { formatDate, relativeTime } from "@/lib/format";
import type { ApprovalRecord } from "@/types";

const statusFilters = [
  { value: "", label: "全部" },
  { value: "PENDING", label: "待审批" },
  { value: "APPROVED", label: "已批准" },
  { value: "REJECTED", label: "已驳回" },
  { value: "RECONCILE", label: "待核对" },
];

const riskLabel: Record<string, string> = { safe_write: "低风险写入", guarded_write: "条件审批", high_risk: "强制审批" };

export function ApprovalsPage({ onChanged }: { onChanged: () => void }) {
  const [items, setItems] = useState<ApprovalRecord[]>([]);
  const [status, setStatus] = useState("");
  const [query, setQuery] = useState("");
  const [loading, setLoading] = useState(true);
  const [selected, setSelected] = useState<ApprovalRecord | null>(null);
  const [resolving, setResolving] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const suffix = status ? `?status=${encodeURIComponent(status)}` : "";
      setItems(await api<ApprovalRecord[]>(`/api/action/approvals${suffix}`));
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载审批列表失败");
    } finally {
      setLoading(false);
    }
  }, [status]);

  useEffect(() => {
    void load();
  }, [load]);

  const visible = items.filter((a) => {
    const q = query.trim().toLowerCase();
    if (!q) return true;
    return [a.flowName, a.toolName, a.requester, a.summary, a.id, a.executionId].some((v) => (v ?? "").toLowerCase().includes(q));
  });

  async function resolve(approval: ApprovalRecord, action: "approved" | "rejected") {
    if (!window.confirm(`确认${action === "approved" ? "批准" : "驳回"}「${approval.flowName}」的写入申请？`)) return;
    setResolving(approval.id);
    try {
      const result = await api<{ status?: string }>(`/api/action/approvals/${approval.id}/resolve`, {
        method: "POST",
        body: { action },
      });
      toast.success(action === "approved" ? `审批已通过，执行结果：${result.status ?? "已恢复"}` : "审批已驳回，执行已终止");
      setSelected(null);
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "审批处理失败");
    } finally {
      setResolving(null);
    }
  }

  return (
    <PageContainer>
      <PageHeader
        title="审批中心"
        description="高风险写入在产生外部副作用前挂起等待人工审批；批准时系统会重新核对流程版本、原密钥权限与来源凭证。"
        actions={
          <Button variant="outline" size="sm" onClick={() => void load()}>
            <RefreshCw className="size-3.5" /> 刷新
          </Button>
        }
      />
      <SectionCard
        title="审批事项"
        description="审批仅控制是否继续执行；不能绕过流程策略和调用主体授权。"
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <div className="flex rounded-md border border-border bg-secondary p-0.5">
              {statusFilters.map((f) => (
                <button key={f.value} type="button" onClick={() => setStatus(f.value)}
                  className={`rounded-sm px-2 py-1 text-[11px] font-medium transition-colors ${status === f.value ? "bg-card text-foreground shadow-xs" : "text-muted-foreground"}`}>
                  {f.label}
                </button>
              ))}
            </div>
            <div className="relative">
              <Search className="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-muted-foreground" />
              <Input className="w-44 pl-8" value={query} onChange={(e) => setQuery(e.target.value)} placeholder="搜索流程、主体、审批号" />
            </div>
          </div>
        }
      >
        {loading ? (
          <LoadingBlock />
        ) : visible.length === 0 ? (
          <EmptyState icon={ClipboardCheck} title="没有审批事项" description="待审批、已批准或已驳回的写入申请会出现在这里。" />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>流程 / 工具</TableHead>
                  <TableHead>调用主体</TableHead>
                  <TableHead>风险等级</TableHead>
                  <TableHead>摘要</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead>提交时间</TableHead>
                  <TableHead className="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {visible.map((a) => (
                  <TableRow key={a.id}>
                    <TableCell>
                      <div className="text-xs font-medium">{a.flowName}</div>
                      <div className="font-mono text-[10px] text-muted-foreground">{a.toolName}</div>
                    </TableCell>
                    <TableCell>
                      <div className="font-mono text-[11px]">{a.requester}</div>
                      <div className="text-[10px] text-muted-foreground">{a.clientSource}</div>
                    </TableCell>
                    <TableCell>
                      <Badge variant={a.riskTier === "high_risk" ? "destructive" : a.riskTier === "guarded_write" ? "warning" : "success"}>
                        {riskLabel[a.riskTier] ?? a.riskTier}
                      </Badge>
                    </TableCell>
                    <TableCell className="max-w-64 truncate text-muted-foreground">{a.summary || "—"}</TableCell>
                    <TableCell><StatusBadge value={a.status} /></TableCell>
                    <TableCell>
                      <div className="text-[11px]" title={formatDate(a.createdAt)}>{relativeTime(a.createdAt)}</div>
                      {a.resolvedAt ? <div className="text-[10px] text-muted-foreground">{a.resolvedBy} 处理于 {formatDate(a.resolvedAt)}</div> : null}
                    </TableCell>
                    <TableCell>
                      <div className="flex justify-end gap-1">
                        <Button variant="outline" size="sm" onClick={() => setSelected(a)}>查看</Button>
                        {a.status === "PENDING" ? (
                          <>
                            <Button variant="outline" size="sm" disabled={resolving === a.id} onClick={() => void resolve(a, "rejected")}>
                              <XCircle className="size-3.5" /> 驳回
                            </Button>
                            <Button size="sm" disabled={resolving === a.id} onClick={() => void resolve(a, "approved")}>
                              <CheckCircle2 className="size-3.5" /> 批准
                            </Button>
                          </>
                        ) : null}
                      </div>
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </div>
        )}
      </SectionCard>

      <Dialog open={!!selected} onOpenChange={(v) => !v && setSelected(null)}>
        <DialogContent className="max-w-2xl">
          <DialogHeader>
            <DialogTitle>审批详情 · {selected?.flowName}</DialogTitle>
            <DialogDescription>审批计划已绑定流程版本、内容摘要与连接快照；处理前请核对拟写入目标与参数。</DialogDescription>
          </DialogHeader>
          <div className="max-h-[64vh] space-y-3 overflow-y-auto border-y border-border px-5 py-4">
            {selected ? (
              <>
                <div className="grid gap-2 text-xs sm:grid-cols-2">
                  <Detail label="状态" value={<StatusBadge value={selected.status} />} />
                  <Detail label="风险等级" value={riskLabel[selected.riskTier] ?? selected.riskTier} />
                  <Detail label="流程 / 工具" value={`${selected.flowName} · ${selected.toolName}`} />
                  <Detail label="调用主体" value={selected.requester} />
                  <Detail label="目标系统" value={selected.targetSystem || "—"} />
                  <Detail label="提交时间" value={formatDate(selected.createdAt)} />
                  <Detail label="执行编号" value={selected.executionId} mono />
                  <Detail label="审批编号" value={selected.id} mono />
                </div>
                <div>
                  <div className="mb-1.5 text-xs font-semibold">审批摘要</div>
                  <p className="rounded-md border border-border bg-muted/25 px-3 py-2 text-xs">{selected.summary || "—"}</p>
                </div>
                <div>
                  <div className="mb-1.5 text-xs font-semibold">预演影响摘要与证据</div>
                  <JsonBlock value={selected.dryRunDiff} />
                </div>
              </>
            ) : null}
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setSelected(null)}>关闭</Button>
            {selected?.status === "PENDING" ? (
              <>
                <Button variant="outline" size="sm" disabled={resolving === selected.id} onClick={() => void resolve(selected, "rejected")}>
                  <XCircle className="size-3.5" /> 驳回
                </Button>
                <Button size="sm" disabled={resolving === selected.id} onClick={() => void resolve(selected, "approved")}>
                  <CheckCircle2 className="size-3.5" /> 批准并继续
                </Button>
              </>
            ) : null}
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}

function Detail({ label, value, mono }: { label: string; value: React.ReactNode; mono?: boolean }) {
  return (
    <div className="rounded-md border border-border bg-muted/25 px-3 py-2">
      <div className="text-[10px] text-muted-foreground">{label}</div>
      <div className={`mt-0.5 break-all text-[11px] ${mono ? "font-mono" : ""}`}>{value}</div>
    </div>
  );
}
