import { useCallback, useEffect, useState } from "react";
import { Plus, RefreshCw, Settings2, UsersRound, Contact, UserCog } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, Field, RoleBadge } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Badge } from "@/components/ui/badge";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import { formatDate, relativeTime } from "@/lib/format";
import type { ConsoleUser } from "@/types";

type DirectoryEntry = {
  id: string;
  vendor: string;
  organization: string;
  version: number;
  sequence: number;
  failed: boolean;
  snapshot?: { units?: Record<string, unknown>; people?: Record<string, unknown>; time?: number; version?: number };
  links?: { source: string; externalId: string; user: string; primary: boolean; review: boolean }[];
};

const vendorLabel: Record<string, string> = { wecom: "企业微信", feishu: "飞书", dingtalk: "钉钉" };

export function UsersDirectoryPage() {
  const [tab, setTab] = useState("users");
  const [users, setUsers] = useState<ConsoleUser[]>([]);
  const [directories, setDirectories] = useState<DirectoryEntry[]>([]);
  const [loading, setLoading] = useState(true);
  const [userOpen, setUserOpen] = useState(false);
  const [userName, setUserName] = useState("");
  const [password, setPassword] = useState("");
  const [role, setRole] = useState("operator");
  const [saving, setSaving] = useState(false);
  const [dirOpen, setDirOpen] = useState(false);
  const [dirKey, setDirKey] = useState("");
  const [dirVendor, setDirVendor] = useState("wecom");
  const [dirOrg, setDirOrg] = useState("");
  const [dirApp, setDirApp] = useState("");
  const [dirSecret, setDirSecret] = useState("");
  const [dirRoot, setDirRoot] = useState("");
  const [dirVersion, setDirVersion] = useState(0);
  const [dirEditing, setDirEditing] = useState(false);
  const [syncing, setSyncing] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [u, d] = await Promise.all([
        api<ConsoleUser[]>("/api/users"),
        api<DirectoryEntry[]>("/api/data/directories").catch(() => [] as DirectoryEntry[]),
      ]);
      setUsers(u);
      setDirectories(Array.isArray(d) ? d : []);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载用户失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  async function createUser() {
    if (saving) return;
    setSaving(true);
    try {
      await api("/api/users", { method: "POST", body: { name: userName.trim(), password, role } });
      toast.success("控制台用户已创建");
      setUserOpen(false);
      setUserName("");
      setPassword("");
      setRole("operator");
      await load();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "创建失败");
    } finally {
      setSaving(false);
    }
  }

  async function toggleUser(user: ConsoleUser) {
    if (!window.confirm(`${user.enabled ? "停用" : "启用"}用户「${user.name}」？${user.enabled ? "其现有会话将立即失效。" : ""}`)) return;
    try {
      await api(`/api/users/${encodeURIComponent(user.name)}`, { method: "PATCH", body: { enabled: !user.enabled } });
      toast.success(user.enabled ? "用户已停用" : "用户已启用");
      await load();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "操作失败");
    }
  }

  function openDirectory(entry?: DirectoryEntry) {
    setDirEditing(!!entry);
    setDirKey(entry?.id ?? "");
    setDirVendor(entry?.vendor ?? "wecom");
    setDirOrg(entry?.organization ?? "");
    setDirApp("");
    setDirSecret("");
    setDirRoot("");
    setDirVersion(entry?.version ?? 0);
    setDirOpen(true);
  }

  async function saveDirectory() {
    if (saving) return;
    setSaving(true);
    try {
      const key = dirKey.trim();
      if (!key) throw new Error("请输入来源标识");
      if (!dirEditing) {
        await api(`/api/data/directories/${encodeURIComponent(key)}`, {
          method: "PUT",
          body: { vendor: dirVendor, organization: dirOrg.trim(), app: dirApp.trim(), secret: dirSecret.trim(), root: dirRoot.trim(), version: 0 },
        });
      } else {
        await api(`/api/data/directories/${encodeURIComponent(key)}`, {
          method: "PUT",
          body: { vendor: dirVendor, organization: dirOrg.trim(), app: dirApp.trim(), secret: dirSecret.trim(), root: dirRoot.trim(), version: dirVersion },
        });
      }
      toast.success("通讯录来源已保存");
      setDirOpen(false);
      await load();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "保存失败");
    } finally {
      setSaving(false);
    }
  }

  async function syncDirectory(key: string) {
    setSyncing(key);
    try {
      await api(`/api/data/directories/${encodeURIComponent(key)}/sync`, { method: "POST" });
      toast.success("通讯录同步完成");
      await load();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "同步失败");
    } finally {
      setSyncing(null);
    }
  }

  return (
    <PageContainer>
      <PageHeader
        title="用户与目录"
        description="控制台账号用于管理后台；业务主体用于 MCP 调用身份。企业通讯录可同步组织成员并在离职时联动停用。"
        actions={
          <Button variant="outline" size="sm" onClick={() => void load()}>
            <RefreshCw className="size-3.5" /> 刷新
          </Button>
        }
      />
      <Tabs value={tab} onValueChange={setTab}>
        <TabsList>
          <TabsTrigger value="users">
            <UsersRound className="mr-1 size-3.5" /> 控制台用户
          </TabsTrigger>
          <TabsTrigger value="directory">
            <Contact className="mr-1 size-3.5" /> 通讯录来源
          </TabsTrigger>
        </TabsList>
        <TabsContent value="users">
          <SectionCard
            title="控制台登录账号"
            description="管理员可创建操作员与审计员账号；控制台账号不能替代 MCP 个人密钥。"
            actions={
              <Button size="sm" onClick={() => { setUserName(""); setPassword(""); setRole("operator"); setUserOpen(true); }}>
                <Plus className="size-3.5" /> 新建用户
              </Button>
            }
          >
            {loading ? (
              <LoadingBlock />
            ) : users.length === 0 ? (
              <EmptyState icon={UserCog} title="还没有控制台用户" />
            ) : (
              <div className="overflow-hidden rounded-md border border-border">
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>用户名</TableHead>
                      <TableHead>角色</TableHead>
                      <TableHead>状态</TableHead>
                      <TableHead>创建时间</TableHead>
                      <TableHead className="text-right">操作</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {users.map((u) => (
                      <TableRow key={u.name}>
                        <TableCell>
                          <div className="font-mono text-xs font-medium">{u.name}</div>
                          <div className="text-[10px] text-muted-foreground">版本 {u.version}</div>
                        </TableCell>
                        <TableCell><RoleBadge role={u.role} /></TableCell>
                        <TableCell>{u.enabled ? <Badge variant="success">启用</Badge> : <Badge variant="destructive">已停用</Badge>}</TableCell>
                        <TableCell className="text-muted-foreground">{formatDate(u.createdAt)}</TableCell>
                        <TableCell>
                          <div className="flex justify-end">
                            <Button variant="outline" size="sm" onClick={() => void toggleUser(u)}>
                              {u.enabled ? "停用" : "启用"}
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
        </TabsContent>
        <TabsContent value="directory">
          <SectionCard
            title="通讯录来源"
            description="支持企业微信、飞书与钉钉的测试组织同步。主来源明确停用成员时会撤销其数据绑定与凭据。"
            actions={
              <>
                <Button variant="outline" size="sm" onClick={() => void load()}>
                  <RefreshCw className="size-3.5" /> 刷新
                </Button>
                <Button size="sm" onClick={() => openDirectory()}>
                  <Plus className="size-3.5" /> 新增来源
                </Button>
              </>
            }
          >
            {loading ? (
              <LoadingBlock />
            ) : directories.length === 0 ? (
              <EmptyState icon={Contact} title="尚未配置企业通讯录" description="本地业务主体可独立使用，无需绑定通讯录来源。" action={<Button size="sm" onClick={() => openDirectory()}><Plus className="size-3.5" />新增来源</Button>} />
            ) : (
              <div className="overflow-hidden rounded-md border border-border">
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>来源标识</TableHead>
                      <TableHead>厂商 / 组织</TableHead>
                      <TableHead>快照</TableHead>
                      <TableHead>状态</TableHead>
                      <TableHead className="text-right">操作</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {directories.map((d) => (
                      <TableRow key={d.id}>
                        <TableCell>
                          <div className="font-mono text-xs font-medium">{d.id}</div>
                          <div className="text-[10px] text-muted-foreground">版本 {d.version} · 事件水位 {d.sequence}</div>
                        </TableCell>
                        <TableCell>
                          <div>{vendorLabel[d.vendor] ?? d.vendor}</div>
                          <div className="text-[10px] text-muted-foreground">{d.organization}</div>
                        </TableCell>
                        <TableCell>
                          <div className="text-xs">{Object.keys(d.snapshot?.people ?? {}).length} 人</div>
                          <div className="text-[10px] text-muted-foreground">
                            {d.snapshot?.time ? relativeTime(d.snapshot.time) : "尚未同步"}
                          </div>
                        </TableCell>
                        <TableCell>
                          {d.failed ? <Badge variant="destructive">同步失败</Badge> : d.snapshot ? <Badge variant="success">已同步</Badge> : <Badge variant="secondary">待同步</Badge>}
                        </TableCell>
                        <TableCell>
                          <div className="flex justify-end gap-1">
                            <Button variant="outline" size="sm" disabled={syncing === d.id} onClick={() => void syncDirectory(d.id)}>
                              {syncing === d.id ? "同步中…" : "同步"}
                            </Button>
                            <Button variant="ghost" size="icon-sm" title="编辑来源" onClick={() => openDirectory(d)}>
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
            <p className="mt-3 text-[11px] leading-relaxed text-muted-foreground">
              说明：通讯录回调签名密钥通过环境变量 <code className="font-mono">PROVID_MCP_EVENTS_&lt;来源标识大写&gt;</code> 注入。管理员在「访问策略」中为已同步的业务主体配置数据绑定。
            </p>
          </SectionCard>
        </TabsContent>
      </Tabs>

      <Dialog open={userOpen} onOpenChange={setUserOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>新建控制台用户</DialogTitle>
            <DialogDescription>密码至少 12 个字符。角色决定管理权限：操作员不可执行管理员敏感操作，审计员仅查看。</DialogDescription>
          </DialogHeader>
          <div className="space-y-3 border-y border-border px-5 py-4">
            <Field label="用户名">
              <Input value={userName} onChange={(e) => setUserName(e.target.value)} placeholder="例如 operator01" />
            </Field>
            <Field label="初始密码">
              <Input type="password" value={password} onChange={(e) => setPassword(e.target.value)} placeholder="至少 12 个字符" />
            </Field>
            <Field label="角色">
              <Select value={role} onValueChange={setRole}>
                <SelectTrigger><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value="admin">管理员</SelectItem>
                  <SelectItem value="operator">操作员</SelectItem>
                  <SelectItem value="auditor">审计员</SelectItem>
                </SelectContent>
              </Select>
            </Field>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setUserOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving} onClick={() => void createUser()}>{saving ? "正在创建…" : "创建用户"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={dirOpen} onOpenChange={setDirOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{dirEditing ? "更新通讯录来源" : "新增通讯录来源"}</DialogTitle>
            <DialogDescription>通讯录来源用于同步组织与成员状态；不影响本地业务主体的独立使用。</DialogDescription>
          </DialogHeader>
          <div className="space-y-3 border-y border-border px-5 py-4">
            <Field label="来源标识" hint="仅使用字母、数字与下划线，例如 wecom-prod。">
              <Input value={dirKey} disabled={dirEditing} onChange={(e) => setDirKey(e.target.value)} placeholder="wecom-prod" />
            </Field>
            <div className="grid grid-cols-2 gap-3">
              <Field label="厂商">
                <Select value={dirVendor} onValueChange={setDirVendor} disabled={dirEditing}>
                  <SelectTrigger><SelectValue /></SelectTrigger>
                  <SelectContent>
                    <SelectItem value="wecom">企业微信</SelectItem>
                    <SelectItem value="feishu">飞书</SelectItem>
                    <SelectItem value="dingtalk">钉钉</SelectItem>
                  </SelectContent>
                </Select>
              </Field>
              <Field label="组织标识">
                <Input value={dirOrg} disabled={dirEditing} onChange={(e) => setDirOrg(e.target.value)} placeholder="组织或租户 ID" />
              </Field>
            </div>
            <Field label="应用 ID">
              <Input value={dirApp} disabled={dirEditing} onChange={(e) => setDirApp(e.target.value)} placeholder="应用标识（corpId / appId / appKey）" />
            </Field>
            <Field label="应用密钥">
              <Input type="password" value={dirSecret} onChange={(e) => setDirSecret(e.target.value)} placeholder="只读通讯录权限密钥" />
            </Field>
            <Field label="根部门 ID">
              <Input value={dirRoot} disabled={dirEditing} onChange={(e) => setDirRoot(e.target.value)} placeholder="例如 1" />
            </Field>
            <p className="text-[11px] text-muted-foreground">企业微信 / 钉钉的根部门应为数字 ID。编辑已有来源时仅可轮换应用密钥。</p>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setDirOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving} onClick={() => void saveDirectory()}>{saving ? "正在保存…" : "保存来源"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}
