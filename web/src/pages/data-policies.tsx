import { useCallback, useEffect, useMemo, useState } from "react";
import { Link2, Plus, RefreshCw, Shield, Trash2, Unlink } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, Field } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { Textarea } from "@/components/ui/textarea";
import { Badge } from "@/components/ui/badge";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import type { DataState, Subject } from "@/types";

type Principal = NonNullable<DataState["principals"]>[number];

const kindLabel: Record<string, string> = { postgres: "PostgreSQL", mysql: "MySQL", doris: "Doris" };

export function DataPoliciesPage({ onChanged }: { onChanged: () => void }) {
  const [state, setState] = useState<DataState | null>(null);
  const [subjects, setSubjects] = useState<Subject[]>([]);
  const [loading, setLoading] = useState(true);
  const [open, setOpen] = useState(false);
  const [editing, setEditing] = useState<Principal | null>(null);
  const [pid, setPid] = useState("");
  const [service, setService] = useState("");
  const [login, setLogin] = useState("");
  const [password, setPassword] = useState("");
  const [region, setRegion] = useState("east");
  const [detail, setDetail] = useState(true);
  const [compat, setCompat] = useState(false);
  const [scopesText, setScopesText] = useState("{}");
  const [version, setVersion] = useState(0);
  const [saving, setSaving] = useState(false);

  const [bindOpen, setBindOpen] = useState(false);
  const [bindSubject, setBindSubject] = useState("");
  const [bindService, setBindService] = useState("");
  const [bindPrincipal, setBindPrincipal] = useState("");
  const [bindDatasets, setBindDatasets] = useState<string[]>([]);
  const [availableDatasets, setAvailableDatasets] = useState<{ dataset: string; namespace: string; table: string }[]>([]);
  const [datasetLoading, setDatasetLoading] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [s, subj] = await Promise.all([api<DataState>("/api/data/state"), api<Subject[]>("/api/subjects")]);
      setState(s);
      setSubjects(subj);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载访问策略失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const sources = Object.keys(state?.sources ?? {});
  const principals = state?.principals ?? [];
  const bindings = Object.entries(state?.bindings ?? {});

  function openPrincipal(p?: Principal) {
    setEditing(p ?? null);
    setPid(p?.id ?? "");
    setService(p?.service ?? sources[0] ?? "");
    setLogin(p?.login ?? "");
    setPassword("");
    setRegion(p?.region ?? "east");
    setDetail(p?.detail ?? true);
    setCompat(p?.compat ?? false);
    setScopesText(JSON.stringify(p?.scopes ?? {}, null, 2));
    setVersion(p?.version ?? 0);
    setOpen(true);
  }

  async function savePrincipal() {
    if (saving) return;
    const id = pid.trim();
    if (!/^[A-Za-z_][A-Za-z0-9_]{0,62}$/.test(id)) {
      toast.error("主体标识需以字母或下划线开头，仅含字母、数字和下划线");
      return;
    }
    if (!/^[A-Za-z_][A-Za-z0-9_]{0,62}$/.test(login.trim())) {
      toast.error("数据库登录名格式不正确");
      return;
    }
    let parsedScopes: unknown;
    try {
      parsedScopes = JSON.parse(scopesText || "{}");
      if (parsedScopes === null || typeof parsedScopes !== "object" || Array.isArray(parsedScopes)) throw new Error("not object");
    } catch {
      toast.error("字段授权范围必须是 JSON 对象，例如 {\"demo.orders\":{\"columns\":[\"region\",\"amount\"],\"metrics\":[\"total_amount\"]}}");
      return;
    }
    if (!password) {
      toast.error(editing ? "编辑数仓主体需重新输入数据库密码以校验连接" : "请输入数据库密码");
      return;
    }
    setSaving(true);
    try {
      await api(`/api/data/principals/${encodeURIComponent(id)}`, {
        method: "PUT",
        body: {
          service,
          login: login.trim(),
          password,
          region: region.trim(),
          detail,
          version,
          scopes: parsedScopes,
          compat,
        },
      });
      toast.success("数仓主体已保存");
      setOpen(false);
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "保存失败");
    } finally {
      setSaving(false);
    }
  }

  async function revokePrincipal(p: Principal) {
    if (!window.confirm(`确认撤销数仓主体「${p.id}」？其所有绑定将被解除，并取消在途查询。`)) return;
    try {
      await api(`/api/data/principals/${encodeURIComponent(p.id)}`, { method: "DELETE" });
      toast.success("数仓主体已撤销");
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "撤销失败");
    }
  }

  async function openBind() {
    const firstSubject = subjects.find((s) => s.enabled)?.name ?? "";
    const firstService = sources[0] ?? "";
    setBindSubject(firstSubject);
    setBindService(firstService);
    const firstPrincipal = principals.find((p) => p.service === firstService)?.id ?? "";
    setBindPrincipal(firstPrincipal);
    setBindDatasets([]);
    setBindOpen(true);
    void loadDatasets(firstService);
  }

  async function loadDatasets(svc: string) {
    if (!svc) {
      setAvailableDatasets([]);
      return;
    }
    setDatasetLoading(true);
    try {
      const page = await api<{ items: { dataset: string; namespace: string; table: string }[] }>(
        `/api/data/releases?service=${encodeURIComponent(svc)}&published=true&page=1&pageSize=200`,
      );
      setAvailableDatasets(page.items ?? []);
    } catch {
      setAvailableDatasets([]);
    } finally {
      setDatasetLoading(false);
    }
  }

  async function saveBinding() {
    if (saving) return;
    if (!bindSubject || !bindService || !bindPrincipal) {
      toast.error("请选择业务主体、数据源与数仓主体");
      return;
    }
    if (bindDatasets.length === 0) {
      toast.error("请至少选择一个已发布数据集");
      return;
    }
    setSaving(true);
    try {
      await api("/api/data/bindings", {
        method: "PUT",
        body: { user: bindSubject, service: bindService, principal: bindPrincipal, datasets: bindDatasets },
      });
      toast.success("数据绑定已保存，关联密钥在下次调用时生效");
      setBindOpen(false);
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "绑定失败");
    } finally {
      setSaving(false);
    }
  }

  async function removeBinding(key: string, principalId: string) {
    const [user, svc] = key.split("/");
    if (!window.confirm(`确认解除主体「${user}」在数据源「${svc}」的绑定？`)) return;
    try {
      await api("/api/data/bindings", {
        method: "PUT",
        body: { user, service: svc, principal: null, datasets: null },
      });
      toast.success("绑定已解除");
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "解除绑定失败");
    }
  }

  const principalName = useMemo(() => new Map(principals.map((p) => [p.id, p])), [principals]);
  const filteredBindPrincipals = principals.filter((p) => p.service === bindService);

  return (
    <PageContainer>
      <PageHeader
        title="访问策略"
        description="数仓主体是连接数据库与行级范围的凭据；业务主体通过绑定获得指定数据集访问权。区域主体缺少隔离列时拒绝访问。"
        actions={
          <>
            <Button variant="outline" size="sm" onClick={() => void load()}>
              <RefreshCw className="size-3.5" /> 刷新
            </Button>
            <Button size="sm" onClick={() => openPrincipal()}>
              <Plus className="size-3.5" /> 新建数仓主体
            </Button>
          </>
        }
      />
      <SectionCard
        title="数仓主体"
        description={`共 ${principals.length} 个数仓主体。支持按数据集配置字段与维度白名单（scopes），默认无明细权限时保守收窄分组维度。`}
        actions={
          <Button variant="outline" size="sm" disabled={principals.length === 0 || sources.length === 0} onClick={() => void openBind()}>
            <Link2 className="size-3.5" /> 新增主体绑定
          </Button>
        }
      >
        {loading ? (
          <LoadingBlock />
        ) : principals.length === 0 ? (
          <EmptyState icon={Shield} title="还没有数仓主体" description="登记数据源后，创建仅具只读权限的数据库主体并填写区域范围。" action={<Button size="sm" onClick={() => openPrincipal()}><Plus className="size-3.5" />新建数仓主体</Button>} />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>主体标识</TableHead>
                  <TableHead>数据源</TableHead>
                  <TableHead>数据库登录名</TableHead>
                  <TableHead>区域 / 明细 / 兼容</TableHead>
                  <TableHead>版本</TableHead>
                  <TableHead className="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {principals.map((p) => (
                  <TableRow key={p.id}>
                    <TableCell><span className="font-mono text-xs font-medium">{p.id}</span></TableCell>
                    <TableCell className="font-mono text-[11px]">{p.service}</TableCell>
                    <TableCell className="font-mono text-[11px]">{p.login}</TableCell>
                    <TableCell>
                      <div className="flex flex-wrap gap-1">
                        <Badge variant="outline">区域 {p.region}</Badge>
                        <Badge variant={p.detail ? "success" : "secondary"}>{p.detail ? "允许明细" : "仅指标"}</Badge>
                        {p.compat ? <Badge variant="warning">兼容模式</Badge> : null}
                      </div>
                    </TableCell>
                    <TableCell>v{p.version}</TableCell>
                    <TableCell>
                      <div className="flex justify-end gap-1">
                        <Button variant="ghost" size="sm" onClick={() => openPrincipal(p)}>编辑</Button>
                        <Button variant="ghost" size="icon-sm" title="撤销主体" onClick={() => void revokePrincipal(p)}>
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

      <SectionCard title="业务主体数据绑定" description={`共 ${bindings.length} 个绑定。绑定成功前系统会按最小可见权限校验数据库连接与隔离策略。`}>
        {bindings.length === 0 ? (
          <EmptyState icon={Link2} title="还没有数据绑定" description="将业务主体绑定到数仓主体与已发布数据集后，该主体才能通过 MCP 查询数据。" />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>业务主体</TableHead>
                  <TableHead>数据源</TableHead>
                  <TableHead>数仓主体</TableHead>
                  <TableHead>数据库登录名</TableHead>
                  <TableHead>区域</TableHead>
                  <TableHead className="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {bindings.map(([key, principalId]) => {
                  const [user, svc] = key.split("/");
                  const p = principalName.get(principalId);
                  return (
                    <TableRow key={key}>
                      <TableCell><span className="font-mono text-xs font-medium">{user}</span></TableCell>
                      <TableCell className="font-mono text-[11px]">{svc}</TableCell>
                      <TableCell className="font-mono text-[11px]">{principalId}</TableCell>
                      <TableCell className="font-mono text-[11px]">{p?.login ?? "—"}</TableCell>
                      <TableCell>{p?.region ?? "—"}</TableCell>
                      <TableCell>
                        <div className="flex justify-end">
                          <Button variant="ghost" size="sm" onClick={() => void removeBinding(key, principalId)}>
                            <Unlink className="size-3.5" /> 解除
                          </Button>
                        </div>
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          </div>
        )}
      </SectionCard>

      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent className="max-w-2xl">
          <DialogHeader>
            <DialogTitle>{editing ? `编辑数仓主体 · ${editing.id}` : "新建数仓主体"}</DialogTitle>
            <DialogDescription>数据库登录名建议使用仅具只读权限的受限账号。保存前会验证账号权限与数据源隔离能力。</DialogDescription>
          </DialogHeader>
          <div className="max-h-[64vh] space-y-3 overflow-y-auto border-y border-border px-5 py-4">
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="主体标识">
                <Input value={pid} disabled={!!editing} onChange={(e) => setPid(e.target.value)} placeholder="例如 east_reader" />
              </Field>
              <Field label="所属数据源">
                <Select value={service} onValueChange={setService} disabled={!!editing}>
                  <SelectTrigger><SelectValue placeholder="选择数据源" /></SelectTrigger>
                  <SelectContent>{sources.map((s) => <SelectItem key={s} value={s}>{s}</SelectItem>)}</SelectContent>
                </Select>
              </Field>
            </div>
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="数据库登录名">
                <Input value={login} onChange={(e) => setLogin(e.target.value)} placeholder="只读账号" />
              </Field>
              <Field label="数据库密码" hint={editing ? "保存时会重新校验连接，需重新输入密码。" : "密码仅保存在加密状态库中。"}>
                <Input type="password" value={password} onChange={(e) => setPassword(e.target.value)} placeholder="数据库密码" />
              </Field>
            </div>
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="区域范围" hint="PostgreSQL / Doris 为行级策略中允许的区域值；MySQL 兼容模式下缺少隔离列时使用 * 表示全量主体。">
                <Input value={region} onChange={(e) => setRegion(e.target.value)} placeholder="east / west / *" />
              </Field>
              <div className="grid grid-cols-2 gap-2">
                <div className="flex flex-col justify-center gap-1.5 rounded-md border border-border bg-muted/25 px-3 py-2">
                  <span className="text-xs font-medium">允许明细查询</span>
                  <Switch checked={detail} onCheckedChange={setDetail} aria-label="允许明细查询" />
                </div>
                <div className="flex flex-col justify-center gap-1.5 rounded-md border border-border bg-muted/25 px-3 py-2">
                  <span className="text-xs font-medium">MySQL 兼容模式</span>
                  <Switch checked={compat} onCheckedChange={setCompat} aria-label="MySQL 兼容模式" />
                </div>
              </div>
            </div>
            <Field
              label="字段与维度授权范围（scopes JSON，可选）"
              hint='留空 {} 表示使用数据集全量发布字段与指标。示例：{"demo.orders":{"columns":["region","amount"],"metrics":["total_amount"],"dimensions":["region"],"filters":["region"]}}'
            >
              <Textarea rows={5} className="font-mono text-[11px]" value={scopesText} onChange={(e) => setScopesText(e.target.value)} />
            </Field>
            <p className="text-[11px] leading-relaxed text-muted-foreground">
              当前数据源类型：{state?.sources?.[service] ? kindLabel[state.sources[service].kind] ?? state.sources[service].kind : "未选择"}。兼容模式仅适用于支持该能力的方言；区域主体访问缺少隔离列的资产时会被拒绝。
            </p>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving || !service} onClick={() => void savePrincipal()}>{saving ? "正在校验并保存…" : "保存数仓主体"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={bindOpen} onOpenChange={setBindOpen}>
        <DialogContent className="max-w-xl">
          <DialogHeader>
            <DialogTitle>新增数据绑定</DialogTitle>
            <DialogDescription>将业务主体绑定到选定数仓主体与已发布数据集，绑定前会校验该主体对目标表的只读可见范围。</DialogDescription>
          </DialogHeader>
          <div className="max-h-[62vh] space-y-3 overflow-y-auto border-y border-border px-5 py-4">
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="业务主体">
                <Select value={bindSubject} onValueChange={setBindSubject}>
                  <SelectTrigger><SelectValue placeholder="选择业务主体" /></SelectTrigger>
                  <SelectContent>
                    {subjects.map((s) => <SelectItem key={s.name} value={s.name} disabled={!s.enabled}>{s.name}</SelectItem>)}
                  </SelectContent>
                </Select>
              </Field>
              <Field label="数据源">
                <Select value={bindService} onValueChange={(v) => { setBindService(v); setBindPrincipal(principals.find((p) => p.service === v)?.id ?? ""); setBindDatasets([]); void loadDatasets(v); }}>
                  <SelectTrigger><SelectValue placeholder="选择数据源" /></SelectTrigger>
                  <SelectContent>{sources.map((s) => <SelectItem key={s} value={s}>{s}</SelectItem>)}</SelectContent>
                </Select>
              </Field>
            </div>
            <Field label="数仓主体">
              <Select value={bindPrincipal} onValueChange={setBindPrincipal}>
                <SelectTrigger><SelectValue placeholder={filteredBindPrincipals.length ? "选择数仓主体" : "该数据源暂无数仓主体"} /></SelectTrigger>
                <SelectContent>
                  {filteredBindPrincipals.map((p) => (
                    <SelectItem key={p.id} value={p.id}>{p.id} · {p.login} · 区域 {p.region}</SelectItem>
                  ))}
                </SelectContent>
              </Select>
            </Field>
            <Field label="已发布数据集">
              {datasetLoading ? (
                <p className="text-xs text-muted-foreground">正在加载数据集…</p>
              ) : availableDatasets.length === 0 ? (
                <p className="text-xs text-muted-foreground">该数据源暂无已发布数据集，请先到「目录与指标」发布。</p>
              ) : (
                <div className="max-h-48 space-y-1.5 overflow-y-auto rounded-md border border-border p-2">
                  {availableDatasets.map((d) => {
                    const checked = bindDatasets.includes(d.dataset);
                    return (
                      <label key={d.dataset} className="flex cursor-pointer items-center gap-2 rounded px-1.5 py-1 text-xs hover:bg-muted/40">
                        <input
                          type="checkbox"
                          className="size-3.5 accent-[var(--primary)]"
                          checked={checked}
                          onChange={() => setBindDatasets((list) => (checked ? list.filter((x) => x !== d.dataset) : [...list, d.dataset]))}
                        />
                        <span className="font-mono text-[11px]">{d.dataset}</span>
                        <span className="text-[10px] text-muted-foreground">{d.namespace}.{d.table}</span>
                      </label>
                    );
                  })}
                </div>
              )}
            </Field>
            <p className="text-[11px] text-muted-foreground">保存绑定会调用数仓主体对目标数据集的可见性校验；若行级隔离策略不匹配，系统将拒绝绑定。</p>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setBindOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving || datasetLoading || bindDatasets.length === 0} onClick={() => void saveBinding()}>{saving ? "正在校验并绑定…" : "保存绑定"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}
