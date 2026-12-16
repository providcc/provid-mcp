import { useCallback, useEffect, useState } from "react";
import { RefreshCw, Search } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, StatusBadge, JsonBlock } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Badge } from "@/components/ui/badge";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import { formatDate } from "@/lib/format";
import type { AuditRecord } from "@/types";

const categoryLabel: Record<string, string> = {
  DATA_QUERY: "数据查询",
  DATA_GOVERNANCE: "数据治理",
  ACTION_EXEC: "动作执行",
  ACTION_GOVERNANCE: "动作治理",
  IMPORT: "文件导入",
  GOVERNANCE: "平台治理",
};

export function AuditPage() {
  const [items, setItems] = useState<AuditRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [category, setCategory] = useState("all");
  const [query, setQuery] = useState("");
  const [selected, setSelected] = useState<AuditRecord | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      setItems(await api<AuditRecord[]>("/api/audit?limit=300"));
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载审计日志失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const categories = Array.from(new Set(items.map((e) => e.category).filter(Boolean))) as string[];
  const visible = items.filter((e) => {
    if (category !== "all" && e.category !== category) return false;
    const q = query.trim().toLowerCase();
    if (!q) return true;
    return [e.actor, e.subject, e.action, e.target, e.outcome, e.id, e.client].some((v) => (v ?? "").toLowerCase().includes(q));
  });

  return (
    <PageContainer>
      <PageHeader
        title="审计日志"
        description="统一展示平台治理操作（用户、主体、密钥、流程、连接）与数据域查询、动作执行、审批及导入事件。"
        actions={
          <Button variant="outline" size="sm" onClick={() => void load()}>
            <RefreshCw className="size-3.5" /> 刷新
          </Button>
        }
      />
      <SectionCard
        title="审计事件流"
        description={`共加载 ${items.length} 条，当前筛选 ${visible.length} 条。事件按时间倒序合并展示。`}
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <Select value={category} onValueChange={setCategory}>
              <SelectTrigger className="w-32"><SelectValue /></SelectTrigger>
              <SelectContent>
                <SelectItem value="all">全部类别</SelectItem>
                {categories.map((c) => <SelectItem key={c} value={c}>{categoryLabel[c] ?? c}</SelectItem>)}
              </SelectContent>
            </Select>
            <div className="relative">
              <Search className="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-muted-foreground" />
              <Input className="w-52 pl-8" value={query} onChange={(e) => setQuery(e.target.value)} placeholder="搜索操作人、动作、对象或结果" />
            </div>
          </div>
        }
      >
        {loading ? (
          <LoadingBlock />
        ) : visible.length === 0 ? (
          <EmptyState title="没有匹配的审计记录" description="调整筛选条件或等待新的操作事件产生。" />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>时间</TableHead>
                  <TableHead>操作人 / 主体</TableHead>
                  <TableHead>类别</TableHead>
                  <TableHead>动作</TableHead>
                  <TableHead>对象</TableHead>
                  <TableHead>结果</TableHead>
                  <TableHead>客户端</TableHead>
                  <TableHead className="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {visible.map((e) => (
                  <TableRow key={`${e.source ?? "p"}-${e.id}`}>
                    <TableCell className="whitespace-nowrap text-[11px] text-muted-foreground" title={formatDate(e.time)}>{formatDate(e.time)}</TableCell>
                    <TableCell>
                      <div className="text-xs">{e.actor ?? e.subject ?? "system"}</div>
                      {e.subject && e.subject !== e.actor ? <div className="font-mono text-[10px] text-muted-foreground">主体 {e.subject}</div> : null}
                    </TableCell>
                    <TableCell><Badge variant="outline">{categoryLabel[e.category ?? ""] ?? e.category ?? "—"}</Badge></TableCell>
                    <TableCell><code className="font-mono text-[11px]">{e.action ?? "—"}</code></TableCell>
                    <TableCell className="max-w-52 truncate font-mono text-[11px]">{e.target || "—"}</TableCell>
                    <TableCell><StatusBadge value={e.outcome} /></TableCell>
                    <TableCell className="text-[11px] text-muted-foreground">{e.client || "—"}</TableCell>
                    <TableCell>
                      <div className="flex justify-end">
                        <Button variant="ghost" size="sm" onClick={() => setSelected(e)}>详情</Button>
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
        <DialogContent className="max-w-xl">
          <DialogHeader>
            <DialogTitle>审计事件详情</DialogTitle>
            <DialogDescription>{selected?.id}</DialogDescription>
          </DialogHeader>
          <div className="max-h-[60vh] space-y-3 overflow-y-auto border-y border-border px-5 py-4">
            {selected ? (
              <>
                <div className="grid gap-2 text-xs sm:grid-cols-2">
                  <div className="rounded-md border border-border bg-muted/25 px-3 py-2"><div className="text-[10px] text-muted-foreground">时间</div><div className="mt-0.5 text-[11px]">{formatDate(selected.time)}</div></div>
                  <div className="rounded-md border border-border bg-muted/25 px-3 py-2"><div className="text-[10px] text-muted-foreground">结果</div><div className="mt-0.5"><StatusBadge value={selected.outcome} /></div></div>
                  <div className="rounded-md border border-border bg-muted/25 px-3 py-2"><div className="text-[10px] text-muted-foreground">操作人</div><div className="mt-0.5 text-[11px]">{selected.actor ?? "—"}</div></div>
                  <div className="rounded-md border border-border bg-muted/25 px-3 py-2"><div className="text-[10px] text-muted-foreground">业务主体</div><div className="mt-0.5 font-mono text-[11px]">{selected.subject ?? "—"}</div></div>
                  <div className="rounded-md border border-border bg-muted/25 px-3 py-2"><div className="text-[10px] text-muted-foreground">类别</div><div className="mt-0.5 text-[11px]">{categoryLabel[selected.category ?? ""] ?? selected.category ?? "—"}</div></div>
                  <div className="rounded-md border border-border bg-muted/25 px-3 py-2"><div className="text-[10px] text-muted-foreground">耗时</div><div className="mt-0.5 text-[11px]">{selected.elapsedMs ? `${selected.elapsedMs} ms` : "—"}</div></div>
                </div>
                <div>
                  <div className="mb-1.5 text-xs font-semibold">事件详情</div>
                  <JsonBlock value={selected.detail ?? { action: selected.action, target: selected.target, source: selected.source }} />
                </div>
              </>
            ) : null}
          </div>
          <DialogFooter><Button variant="outline" size="sm" onClick={() => setSelected(null)}>关闭</Button></DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}
