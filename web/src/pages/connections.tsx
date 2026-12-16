import { useCallback, useEffect, useState } from "react";
import { Cable, Pencil, Plus, PlugZap, RefreshCw, Trash2 } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, Field, StatusBadge } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Badge } from "@/components/ui/badge";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import { formatDate } from "@/lib/format";
import type { ConnectionRecord } from "@/types";

export const connectionKinds = [
  { value: "http", label: "HTTP 接口" },
  { value: "webhook", label: "Webhook" },
  { value: "soap", label: "SOAP / WebService" },
  { value: "im_bot", label: "消息通知" },
  { value: "postgres", label: "PostgreSQL" },
  { value: "mysql", label: "MySQL / MariaDB" },
  { value: "doris", label: "Apache Doris" },
  { value: "data_mcp", label: "数据查询服务" },
  { value: "smtp", label: "SMTP 邮件" },
  { value: "tcp", label: "TCP Socket" },
  { value: "sftp", label: "SFTP" },
  { value: "ftp", label: "FTP" },
  { value: "kafka", label: "Kafka" },
  { value: "rabbitmq", label: "RabbitMQ" },
  { value: "rocketmq", label: "RocketMQ" },
  { value: "mqtt", label: "MQTT" },
  { value: "jms", label: "JMS" },
  { value: "dubbo", label: "Dubbo（需插件）" },
  { value: "sap_rfc", label: "RFC / BAPI（需扩展模块）" },
  { value: "oracle", label: "Oracle（需扩展驱动）" },
  { value: "mssql", label: "SQL Server（需扩展驱动）" },
];

const kindLabel = Object.fromEntries(connectionKinds.map((k) => [k.value, k.label]));

export function ConnectionsPage({ onChanged }: { onChanged: () => void }) {
  const [items, setItems] = useState<ConnectionRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [open, setOpen] = useState(false);
  const [editing, setEditing] = useState<ConnectionRecord | null>(null);
  const [name, setName] = useState("");
  const [kind, setKind] = useState("http");
  const [endpoint, setEndpoint] = useState("https://");
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [description, setDescription] = useState("");
  const [optionsText, setOptionsText] = useState("{}");
  const [saving, setSaving] = useState(false);
  const [testingId, setTestingId] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      setItems(await api<ConnectionRecord[]>("/api/action/connections"));
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载连接失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  function openCreate() {
    setEditing(null);
    setName("");
    setKind("http");
    setEndpoint("https://");
    setUsername("");
    setPassword("");
    setDescription("");
    setOptionsText("{}");
    setOpen(true);
  }

  function openEdit(c: ConnectionRecord) {
    setEditing(c);
    setName(c.name);
    setKind(c.kind);
    setEndpoint(c.endpoint);
    setUsername(c.username ?? "");
    setPassword("");
    setDescription(c.description ?? "");
    setOptionsText(JSON.stringify(c.options ?? {}, null, 2));
    setOpen(true);
  }

  async function save() {
    if (saving) return;
    if (name.trim().length < 2) {
      toast.error("连接名称需为 2–60 个字符");
      return;
    }
    if (!/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\/.+/.test(endpoint.trim())) {
      toast.error("服务地址需包含协议前缀，例如 https://api.example.com 或 postgres://user@host:5432/db");
      return;
    }
    let options: Record<string, unknown> = {};
    try {
      const parsed = JSON.parse(optionsText.trim() || "{}");
      if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) throw new Error("必须是 JSON 对象");
      options = parsed as Record<string, unknown>;
    } catch (err) {
      toast.error(`高级选项不是合法 JSON 对象：${err instanceof Error ? err.message : "解析失败"}`);
      return;
    }
    setSaving(true);
    try {
      if (editing) {
        await api(`/api/action/connections/${editing.id}`, {
          method: "PUT",
          body: { name: name.trim(), kind, endpoint: endpoint.trim(), username: username.trim(), password: password || undefined, description: description.trim(), options },
        });
        toast.success("连接已更新");
      } else {
        await api("/api/action/connections", {
          method: "POST",
          body: { name: name.trim(), kind, endpoint: endpoint.trim(), username: username.trim(), password, description: description.trim(), options },
        });
        toast.success("连接已创建");
      }
      setOpen(false);
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "保存失败");
    } finally {
      setSaving(false);
    }
  }

  async function test(c: ConnectionRecord) {
    setTestingId(c.id);
    try {
      const result = await api<{ ok: boolean; message: string; latencyMs: number }>(`/api/action/connections/${c.id}/test`, { method: "POST" });
      if (result.ok) toast.success(`${result.message} · ${result.latencyMs} ms`);
      else toast.error(result.message);
      await load();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "连接测试失败");
    } finally {
      setTestingId(null);
    }
  }

  async function remove(c: ConnectionRecord) {
    if (!window.confirm(`确认删除连接「${c.name}」？引用该连接的流程发布前需先替换连接。`)) return;
    try {
      await api(`/api/action/connections/${c.id}`, { method: "DELETE" });
      toast.success("连接已删除");
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "删除失败");
    }
  }

  const supported = items.filter((c) => ["http", "webhook", "soap", "im_bot", "postgres", "mysql", "doris", "data_mcp", "smtp", "tcp", "sftp", "ftp", "kafka", "rabbitmq", "rocketmq", "mqtt", "jms"].includes(c.kind)).length;

  return (
    <PageContainer>
      <PageHeader
        title="下游连接"
        description="配置流程中访问外部系统所需的连接与凭据；密码与密钥使用统一主密钥进行 AAD 绑定加密存储。"
        actions={
          <>
            <Button variant="outline" size="sm" onClick={() => void load()}>
              <RefreshCw className="size-3.5" /> 刷新
            </Button>
            <Button size="sm" onClick={openCreate}>
              <Plus className="size-3.5" /> 新建连接
            </Button>
          </>
        }
      />
      <SectionCard title="连接列表" description={`共 ${items.length} 个连接 · ${supported} 个可直接用于已发布流程`}>
        {loading ? (
          <LoadingBlock />
        ) : items.length === 0 ? (
          <EmptyState icon={Cable} title="还没有下游连接" description="创建 HTTP、SOAP、消息通知或外部数据库连接后，即可在流程编排中引用。" action={<Button size="sm" onClick={openCreate}><Plus className="size-3.5" />新建连接</Button>} />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>连接</TableHead>
                  <TableHead>类型</TableHead>
                  <TableHead>服务地址</TableHead>
                  <TableHead>凭据</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead className="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {items.map((c) => (
                  <TableRow key={c.id}>
                    <TableCell>
                      <div className="text-xs font-medium">{c.name}</div>
                      <div className="max-w-64 truncate text-[10px] text-muted-foreground">{c.description || c.id}</div>
                    </TableCell>
                    <TableCell><Badge variant="outline">{kindLabel[c.kind] ?? c.kind}</Badge></TableCell>
                    <TableCell className="max-w-72 break-all font-mono text-[11px]">{c.endpoint}</TableCell>
                    <TableCell>
                      <div className="text-[11px]">{c.username ? `用户：${c.username}` : "无用户名"}</div>
                      <div className="text-[10px] text-muted-foreground">{c.hasCredentials ? "已保存加密凭据" : "未保存密码"}</div>
                    </TableCell>
                    <TableCell>
                      <StatusBadge value={c.status?.toUpperCase()} />
                      <div className="mt-0.5 text-[10px] text-muted-foreground">{formatDate(c.updatedAt)}</div>
                    </TableCell>
                    <TableCell>
                      <div className="flex justify-end gap-1">
                        <Button variant="outline" size="sm" disabled={testingId === c.id} onClick={() => void test(c)}>
                          <PlugZap className="size-3.5" /> {testingId === c.id ? "测试中…" : "测试"}
                        </Button>
                        <Button variant="ghost" size="icon-sm" title="编辑连接" onClick={() => openEdit(c)}>
                          <Pencil className="size-3.5" />
                        </Button>
                        <Button variant="ghost" size="icon-sm" title="删除连接" onClick={() => void remove(c)}>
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
        <p className="mt-3 text-[11px] leading-relaxed text-muted-foreground">
          HTTP / Webhook / SOAP / 通知、数据库、SMTP、TCP、SFTP / FTP 与消息队列连接可用于已发布流程；Dubbo 需安装连接器插件，RFC / Oracle / SQL Server 需扩展驱动，未具备时发布校验会拒绝。
        </p>
      </SectionCard>

      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{editing ? `编辑连接 · ${editing.name}` : "新建下游连接"}</DialogTitle>
            <DialogDescription>连接地址与凭据保存后仅在执行与测试时解密使用；更新密码时留空可保留原凭据。</DialogDescription>
          </DialogHeader>
          <div className="space-y-3 border-y border-border px-5 py-4">
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="连接名称">
                <Input value={name} onChange={(e) => setName(e.target.value)} placeholder="例如 订单写入接口" maxLength={60} />
              </Field>
              <Field label="连接类型">
                <Select value={kind} onValueChange={setKind}>
                  <SelectTrigger><SelectValue /></SelectTrigger>
                  <SelectContent>
                    {connectionKinds.map((k) => <SelectItem key={k.value} value={k.value}>{k.label}</SelectItem>)}
                  </SelectContent>
                </Select>
              </Field>
            </div>
            <Field label="服务地址" hint="例如 https://api.example.com 或 postgres://user@host:5432/db。必须包含协议前缀。">
              <Input className="font-mono text-xs" value={endpoint} onChange={(e) => setEndpoint(e.target.value)} placeholder="https://api.example.com" />
            </Field>
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="用户名（可选）">
                <Input value={username} onChange={(e) => setUsername(e.target.value)} placeholder="数据库或服务账号" />
              </Field>
              <Field label="密码 / 密钥（可选）">
                <Input type="password" value={password} onChange={(e) => setPassword(e.target.value)} placeholder={editing?.hasCredentials ? "留空保留原凭据" : "可选"} />
              </Field>
            </div>
            <Field label="说明（可选）">
              <Textarea rows={2} value={description} onChange={(e) => setDescription(e.target.value)} placeholder="用途、负责人或目标系统说明" />
            </Field>
            <Field label="高级选项（JSON 对象，可选）" hint='协议连接器选项，例如 SFTP 严格主机校验 {"strictHostKeyChecking":true}、Kafka 安全参数、JMS 的 jndi.* 配置等；不要在选项中填写密码。'>
              <Textarea rows={3} className="font-mono text-[11px]" spellCheck={false} value={optionsText} onChange={(e) => setOptionsText(e.target.value)} placeholder="{}" />
            </Field>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving} onClick={() => void save()}>{saving ? "正在保存…" : "保存连接"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}
