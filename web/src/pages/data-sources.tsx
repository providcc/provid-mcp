import { useCallback, useEffect, useState } from "react";
import { Activity, Database, Plus, RefreshCw, ScanSearch, Settings2 } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, Field, JsonBlock } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { Badge } from "@/components/ui/badge";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import type { DataState } from "@/types";

const kindOptions = [
  { value: "postgres", label: "PostgreSQL" },
  { value: "mysql", label: "MySQL / MariaDB" },
  { value: "doris", label: "Apache Doris" },
];

type SourceValue = { kind: string; host: string; port: number; database: string; version: number };

export function DataSourcesPage() {
  const [state, setState] = useState<DataState | null>(null);
  const [loading, setLoading] = useState(true);
  const [sourceOpen, setSourceOpen] = useState(false);
  const [editingKey, setEditingKey] = useState<string | null>(null);
  const [serviceKey, setServiceKey] = useState("");
  const [kind, setKind] = useState("postgres");
  const [host, setHost] = useState("127.0.0.1");
  const [port, setPort] = useState("5432");
  const [database, setDatabase] = useState("postgres");
  const [version, setVersion] = useState(0);
  const [saving, setSaving] = useState(false);
  const [inspectOpen, setInspectOpen] = useState(false);
  const [inspectService, setInspectService] = useState("");
  const [inspectLogin, setInspectLogin] = useState("");
  const [inspectPassword, setInspectPassword] = useState("");
  const [inspectBusy, setInspectBusy] = useState(false);
  const [inspectReport, setInspectReport] = useState<unknown>(null);
  const [lineageOpen, setLineageOpen] = useState(false);
  const [lineageService, setLineageService] = useState("");
  const [lineageLogin, setLineageLogin] = useState("");
  const [lineagePassword, setLineagePassword] = useState("");
  const [lineageDb, setLineageDb] = useState("");
  const [lineageBusy, setLineageBusy] = useState(false);
  const [lineageResult, setLineageResult] = useState<unknown>(null);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      setState(await api<DataState>("/api/data/state"));
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载数据源失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  function openSource(key?: string, value?: SourceValue) {
    setEditingKey(key ?? null);
    setServiceKey(key ?? "");
    setKind(value?.kind ?? "postgres");
    setHost(value?.host ?? "127.0.0.1");
    setPort(String(value?.port ?? 5432));
    setDatabase(value?.database ?? "postgres");
    setVersion(value?.version ?? 0);
    setSourceOpen(true);
  }

  async function saveSource() {
    if (saving) return;
    const key = serviceKey.trim();
    if (!/^[A-Za-z_][A-Za-z0-9_]{0,62}$/.test(key)) {
      toast.error("服务标识需以字母或下划线开头，仅含字母、数字和下划线");
      return;
    }
    setSaving(true);
    try {
      await api(`/api/data/sources/${encodeURIComponent(key)}`, {
        method: "PUT",
        body: { kind, host: host.trim(), port: Number(port), database: database.trim(), version },
      });
      toast.success("数据源已保存");
      setSourceOpen(false);
      await load();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "保存失败");
    } finally {
      setSaving(false);
    }
  }

  async function inspect() {
    if (inspectBusy) return;
    setInspectBusy(true);
    setInspectReport(null);
    try {
      const report = await api(`/api/data/sources/${encodeURIComponent(inspectService)}/inspect`, {
        method: "POST",
        body: { login: inspectLogin.trim(), password: inspectPassword },
      });
      setInspectReport(report);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "结构探测失败");
    } finally {
      setInspectBusy(false);
    }
  }

  async function syncLineage() {
    if (lineageBusy) return;
    setLineageBusy(true);
    setLineageResult(null);
    try {
      const result = await api(`/api/data/sources/${encodeURIComponent(lineageService)}/lineage`, {
        method: "POST",
        body: { login: lineageLogin.trim(), password: lineagePassword, db: lineageDb.trim() || null },
      });
      setLineageResult(result);
      toast.success("血缘采集完成");
      await load();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "血缘采集失败");
    } finally {
      setLineageBusy(false);
    }
  }

  const sources = Object.entries(state?.sources ?? {});
  const stats = state?.catalogStats ?? {};

  return (
    <PageContainer>
      <PageHeader
        title="数据源管理"
        description="数据查询支持 PostgreSQL、MySQL/MariaDB 与 Apache Doris；通过独立数仓主体和绑定控制行级范围。"
        actions={
          <>
            <Button variant="outline" size="sm" onClick={() => void load()}>
              <RefreshCw className="size-3.5" /> 刷新
            </Button>
            <Button size="sm" onClick={() => openSource()}>
              <Plus className="size-3.5" /> 新增数据源
            </Button>
          </>
        }
      />
      <SectionCard
        title="已登记数据源"
        description={`共 ${sources.length} 个数据源 · ${stats.releases ?? 0} 个数据集 · ${stats.published ?? 0} 个已发布 · ${stats.metrics ?? 0} 个指标`}
      >
        {loading ? (
          <LoadingBlock />
        ) : sources.length === 0 ? (
          <EmptyState icon={Database} title="还没有数据源" description="登记 PostgreSQL、MySQL 或 Doris 连接后，可在「目录与指标」发布数据集。" action={<Button size="sm" onClick={() => openSource()}><Plus className="size-3.5" />新增数据源</Button>} />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>服务标识</TableHead>
                  <TableHead>类型</TableHead>
                  <TableHead>连接地址</TableHead>
                  <TableHead>数据库</TableHead>
                  <TableHead>版本</TableHead>
                  <TableHead className="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {sources.map(([key, value]) => (
                  <TableRow key={key}>
                    <TableCell><span className="font-mono text-xs font-medium">{key}</span></TableCell>
                    <TableCell><Badge variant="outline">{kindOptions.find((k) => k.value === value.kind)?.label ?? value.kind}</Badge></TableCell>
                    <TableCell className="font-mono text-[11px]">{value.host}:{value.port}</TableCell>
                    <TableCell className="font-mono text-[11px]">{value.database}</TableCell>
                    <TableCell>v{value.version}</TableCell>
                    <TableCell>
                      <div className="flex justify-end gap-1">
                        <Button variant="outline" size="sm" onClick={() => { setInspectService(key); setInspectLogin(""); setInspectPassword(""); setInspectReport(null); setInspectOpen(true); }}>
                          <ScanSearch className="size-3.5" /> 探测
                        </Button>
                        <Button variant="outline" size="sm" onClick={() => { setLineageService(key); setLineageLogin(""); setLineagePassword(""); setLineageDb(""); setLineageResult(null); setLineageOpen(true); }}>
                          <Activity className="size-3.5" /> 采集血缘
                        </Button>
                        <Button variant="ghost" size="icon-sm" title="编辑数据源" onClick={() => openSource(key, value)}>
                          <Settings2 className="size-3.5" />
                        </Button>
                      </div>
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </div>
        )}
        <div className="mt-3 grid gap-2 text-[11px] leading-relaxed text-muted-foreground md:grid-cols-3">
          <div className="rounded-md border border-border bg-muted/25 p-2.5"><strong className="text-foreground">PostgreSQL：</strong>支持原生行级策略核验与受限账号结构探测，可选托管策略变更。</div>
          <div className="rounded-md border border-border bg-muted/25 p-2.5"><strong className="text-foreground">MySQL：</strong>默认要求受限视图并核验行隔离；显式兼容模式允许基表并由平台强制注入区域条件。</div>
          <div className="rounded-md border border-border bg-muted/25 p-2.5"><strong className="text-foreground">Doris：</strong>支持原生行级策略与异步物化视图血缘；未配置隔离列时区域主体将被拒绝。</div>
        </div>
      </SectionCard>

      <Dialog open={sourceOpen} onOpenChange={setSourceOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{editingKey ? `编辑数据源 · ${editingKey}` : "新增数据源"}</DialogTitle>
            <DialogDescription>数据源的连接凭据由数仓主体单独维护；修改已绑定主体的数据源需先解除相关主体。</DialogDescription>
          </DialogHeader>
          <div className="space-y-3 border-y border-border px-5 py-4">
            <Field label="服务标识" hint="用于工具参数 serviceId 与数据集命名空间，例如 pg / mysql / doris。">
              <Input value={serviceKey} disabled={!!editingKey} onChange={(e) => setServiceKey(e.target.value)} placeholder="例如 pg" />
            </Field>
            <div className="grid grid-cols-2 gap-3">
              <Field label="数据源类型">
                <Select value={kind} onValueChange={(v) => { setKind(v); if (v === "postgres" && port === "5432") setPort("5432"); if (v === "mysql" && port === "5432") setPort("3306"); if (v === "doris" && port === "5432") setPort("9030"); }}>
                  <SelectTrigger><SelectValue /></SelectTrigger>
                  <SelectContent>
                    {kindOptions.map((k) => <SelectItem key={k.value} value={k.value}>{k.label}</SelectItem>)}
                  </SelectContent>
                </Select>
              </Field>
              <Field label="数据库名称">
                <Input value={database} onChange={(e) => setDatabase(e.target.value)} placeholder="例如 postgres" />
              </Field>
            </div>
            <div className="grid grid-cols-[1fr_110px] gap-3">
              <Field label="主机地址">
                <Input value={host} onChange={(e) => setHost(e.target.value)} placeholder="127.0.0.1" />
              </Field>
              <Field label="端口">
                <Input type="number" value={port} onChange={(e) => setPort(e.target.value)} />
              </Field>
            </div>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setSourceOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving} onClick={() => void saveSource()}>{saving ? "正在保存…" : "保存数据源"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={inspectOpen} onOpenChange={setInspectOpen}>
        <DialogContent className="max-w-2xl">
          <DialogHeader>
            <DialogTitle>探测数据源结构 · {inspectService}</DialogTitle>
            <DialogDescription>使用受限账号读取表、视图与列信息；凭据不落库，仅用于本次探测。</DialogDescription>
          </DialogHeader>
          <div className="max-h-[62vh] space-y-3 overflow-y-auto border-y border-border px-5 py-4">
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="数据库登录名"><Input value={inspectLogin} onChange={(e) => setInspectLogin(e.target.value)} placeholder="只读账号" /></Field>
              <Field label="数据库密码"><Input type="password" value={inspectPassword} onChange={(e) => setInspectPassword(e.target.value)} placeholder="密码仅用于本次探测" /></Field>
            </div>
            <Button size="sm" disabled={inspectBusy || !inspectLogin || !inspectPassword} onClick={() => void inspect()}>
              {inspectBusy ? "正在探测…" : "开始探测"}
            </Button>
            {inspectReport ? <JsonBlock value={inspectReport} /> : null}
          </div>
          <DialogFooter><Button variant="outline" size="sm" onClick={() => setInspectOpen(false)}>关闭</Button></DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={lineageOpen} onOpenChange={setLineageOpen}>
        <DialogContent className="max-w-2xl">
          <DialogHeader>
            <DialogTitle>采集实库血缘 · {lineageService}</DialogTitle>
            <DialogDescription>读取数据库系统目录中的视图、物化视图、分区与外键依赖；凭据仅用于本次采集。</DialogDescription>
          </DialogHeader>
          <div className="max-h-[62vh] space-y-3 overflow-y-auto border-y border-border px-6 py-4">
            <div className="grid gap-3 sm:grid-cols-3">
              <Field label="数据库登录名"><Input value={lineageLogin} onChange={(e) => setLineageLogin(e.target.value)} placeholder="只读账号" /></Field>
              <Field label="数据库密码"><Input type="password" value={lineagePassword} onChange={(e) => setLineagePassword(e.target.value)} placeholder="密码" /></Field>
              <Field label="数据库（可选）"><Input value={lineageDb} onChange={(e) => setLineageDb(e.target.value)} placeholder="留空或 * 全部" /></Field>
            </div>
            <Button size="sm" disabled={lineageBusy || !lineageLogin || !lineagePassword} onClick={() => void syncLineage()}>
              {lineageBusy ? "正在采集…" : "开始采集"}
            </Button>
            {lineageResult ? <JsonBlock value={lineageResult} /> : null}
          </div>
          <DialogFooter><Button variant="outline" size="sm" onClick={() => setLineageOpen(false)}>关闭</Button></DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}
