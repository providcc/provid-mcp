import { useCallback, useEffect, useState } from "react";
import { Check, Copy, KeyRound, Plus, RefreshCw, Trash2 } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, Field } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { Badge } from "@/components/ui/badge";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import { formatDate, relativeTime } from "@/lib/format";
import type { KeyRecord, Subject } from "@/types";

const scopeItems = [
  { value: "mcp:read", label: "mcp:read", description: "工具发现、读取、预演、查询状态（必需）" },
  { value: "mcp:sql", label: "mcp:sql", description: "允许受控明细查询 run_select" },
  { value: "mcp:write", label: "mcp:write", description: "允许正式执行动作与确认提交导入" },
];

export function KeysPage({ onChanged }: { onChanged: () => void }) {
  const [keys, setKeys] = useState<KeyRecord[]>([]);
  const [subjects, setSubjects] = useState<Subject[]>([]);
  const [loading, setLoading] = useState(true);
  const [open, setOpen] = useState(false);
  const [name, setName] = useState("");
  const [subject, setSubject] = useState("");
  const [scopes, setScopes] = useState<Record<string, boolean>>({ "mcp:read": true, "mcp:sql": false, "mcp:write": false });
  const [expiresDays, setExpiresDays] = useState("");
  const [saving, setSaving] = useState(false);
  const [issuedKey, setIssuedKey] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [k, s] = await Promise.all([api<KeyRecord[]>("/api/keys"), api<Subject[]>("/api/subjects")]);
      setKeys(k);
      setSubjects(s);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载密钥失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  function openCreate() {
    setName("");
    setSubject(subjects.find((s) => s.enabled)?.name ?? "");
    setScopes({ "mcp:read": true, "mcp:sql": false, "mcp:write": false });
    setExpiresDays("");
    setOpen(true);
  }

  async function create() {
    if (!subject) {
      toast.error("请先创建并选择一个业务主体");
      return;
    }
    if (!scopes["mcp:read"]) {
      toast.error("权限范围必须包含 mcp:read");
      return;
    }
    setSaving(true);
    try {
      const chosen = scopeItems.map((s) => s.value).filter((s) => scopes[s]);
      const res = await api<{ key: string; record: KeyRecord }>("/api/keys", {
        method: "POST",
        body: { name: name.trim() || "未命名密钥", subject, scopes: chosen, expiresDays: expiresDays ? Number(expiresDays) : undefined },
      });
      setOpen(false);
      setIssuedKey(res.key);
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "创建密钥失败");
    } finally {
      setSaving(false);
    }
  }

  async function revoke(key: KeyRecord) {
    if (!window.confirm(`确认吊销密钥「${key.name}」？使用该密钥的 MCP 调用与 OAuth 授权将立即失效。`)) return;
    try {
      await api(`/api/keys/${encodeURIComponent(key.id)}`, { method: "DELETE" });
      toast.success("密钥已吊销");
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "吊销失败");
    }
  }

  async function copyKey() {
    if (!issuedKey) return;
    try {
      await navigator.clipboard.writeText(issuedKey);
      setCopied(true);
      toast.success("密钥已复制");
    } catch {
      toast.error("复制失败，请手动复制");
    }
  }

  return (
    <PageContainer>
      <PageHeader
        title="个人密钥"
        description="个人密钥绑定业务主体，并以 scope 限制可从 MCP 调用的能力。密钥原文仅在创建时显示一次。"
        actions={
          <>
            <Button variant="outline" size="sm" onClick={() => void load()}>
              <RefreshCw className="size-3.5" /> 刷新
            </Button>
            <Button size="sm" onClick={openCreate}>
              <Plus className="size-3.5" /> 签发密钥
            </Button>
          </>
        }
      />
      <SectionCard title="密钥列表" description={`共 ${keys.length} 把密钥。吊销后不可恢复，请使用新的密钥轮换。`}>
        {loading ? (
          <LoadingBlock />
        ) : keys.length === 0 ? (
          <EmptyState icon={KeyRound} title="还没有个人密钥" description="签发一把密钥用于 MCP 客户端连接，或在授权页完成 OAuth 2.0 授权。" action={<Button size="sm" onClick={openCreate}><Plus className="size-3.5" />签发密钥</Button>} />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>名称 / 前缀</TableHead>
                  <TableHead>业务主体</TableHead>
                  <TableHead>Scope</TableHead>
                  <TableHead>最近使用</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead className="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {keys.map((k) => (
                  <TableRow key={k.id}>
                    <TableCell>
                      <div className="font-medium">{k.name}</div>
                      <div className="font-mono text-[10px] text-muted-foreground">{k.prefix}…</div>
                      <div className="text-[10px] text-muted-foreground">创建于 {formatDate(k.createdAt)}</div>
                    </TableCell>
                    <TableCell>
                      <span className="rounded border border-border bg-muted/40 px-1.5 py-0.5 font-mono text-[11px]">{k.subject}</span>
                    </TableCell>
                    <TableCell>
                      <div className="flex flex-wrap gap-1">
                        {k.scopes.map((s) => (
                          <Badge key={s} variant={s === "mcp:write" ? "warning" : s === "mcp:sql" ? "info" : "secondary"} className="font-mono text-[10px]">
                            {s}
                          </Badge>
                        ))}
                      </div>
                    </TableCell>
                    <TableCell>
                      <div className="text-xs">{k.lastUsedAt ? relativeTime(k.lastUsedAt) : "从未使用"}</div>
                      {k.expiresAt ? <div className="text-[10px] text-muted-foreground">到期：{formatDate(k.expiresAt * 1000)}</div> : <div className="text-[10px] text-muted-foreground">长期有效</div>}
                    </TableCell>
                    <TableCell>
                      {k.revoked ? <Badge variant="destructive">已吊销</Badge> : <Badge variant="success">有效</Badge>}
                    </TableCell>
                    <TableCell>
                      <div className="flex justify-end">
                        <Button variant="ghost" size="icon-sm" title="吊销密钥" disabled={k.revoked} onClick={() => void revoke(k)}>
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

      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>签发个人访问密钥</DialogTitle>
            <DialogDescription>密钥将绑定到所选业务主体。主体还需要具备对应的流程或模板授权才能使用全部能力。</DialogDescription>
          </DialogHeader>
          <div className="space-y-4 border-y border-border px-5 py-4">
            <Field label="密钥名称">
              <Input value={name} onChange={(e) => setName(e.target.value)} placeholder="例如 订单复核助手" maxLength={60} />
            </Field>
            <Field label="业务主体">
              <Select value={subject} onValueChange={setSubject}>
                <SelectTrigger>
                  <SelectValue placeholder="选择业务主体" />
                </SelectTrigger>
                <SelectContent>
                  {subjects.map((s) => (
                    <SelectItem key={s.name} value={s.name} disabled={!s.enabled}>
                      {s.name}{s.enabled ? "" : "（已停用）"}
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
              {subjects.length === 0 ? <p className="text-[11px] text-muted-foreground">尚无业务主体，请先到「主体与权限」创建。</p> : null}
            </Field>
            <Field label="权限范围（Scope）">
              <div className="space-y-2">
                {scopeItems.map((item) => (
                  <div key={item.value} className="flex items-start justify-between gap-3 rounded-md border border-border bg-muted/25 px-3 py-2">
                    <div>
                      <code className="font-mono text-xs font-medium">{item.label}</code>
                      <div className="text-[11px] text-muted-foreground">{item.description}</div>
                    </div>
                    <Switch
                      checked={!!scopes[item.value]}
                      disabled={item.value === "mcp:read"}
                      onCheckedChange={(v) => setScopes((prev) => ({ ...prev, [item.value]: v }))}
                      aria-label={item.label}
                    />
                  </div>
                ))}
              </div>
            </Field>
            <Field label="有效期（天，可选）" hint="留空表示长期有效，建议为临时接入设置有效期。">
              <Input type="number" min={1} value={expiresDays} onChange={(e) => setExpiresDays(e.target.value)} placeholder="例如 90" />
            </Field>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving || subjects.length === 0} onClick={() => void create()}>{saving ? "正在签发…" : "签发密钥"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={!!issuedKey} onOpenChange={(v) => { if (!v) { setIssuedKey(null); setCopied(false); } }}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>个人访问密钥已签发</DialogTitle>
            <DialogDescription>请立即复制并妥善保存。关闭此窗口后无法再次查看完整密钥。</DialogDescription>
          </DialogHeader>
          <div className="space-y-3 border-y border-border px-5 py-4">
            <div className="rounded-md border border-primary/25 bg-primary/5 p-3">
              <code className="block break-all font-mono text-xs">{issuedKey}</code>
            </div>
            <p className="text-[11px] leading-relaxed text-muted-foreground">
              客户端请求 <code className="font-mono">{window.location.origin}/mcp</code> 时，携带请求头{" "}
              <code className="font-mono">Authorization: Bearer &lt;密钥&gt;</code>。请勿把密钥发送到对话中或提交到代码仓库。
            </p>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => { setIssuedKey(null); setCopied(false); }}>我已保存</Button>
            <Button size="sm" onClick={() => void copyKey()}>{copied ? <Check className="size-3.5" /> : <Copy className="size-3.5" />}复制密钥</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}
