import { useEffect, useState } from "react";
import { Info, LockKeyhole, LogOut, Monitor, Moon, Palette, ShieldCheck, Sun, Waypoints } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, Field, JsonBlock } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Badge } from "@/components/ui/badge";
import { api } from "@/lib/api";
import { useTheme } from "@/lib/theme";
import type { McpMeta, UserInfo } from "@/types";

const roleLabel: Record<string, string> = { admin: "管理员", operator: "操作员", auditor: "审计员" };

export function SettingsPage({ user, onLogout }: { user: UserInfo; onLogout: () => void }) {
  const { preference, resolved, setPreference } = useTheme();
  const [meta, setMeta] = useState<McpMeta | null>(null);
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [confirm, setConfirm] = useState("");
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    void api<McpMeta>("/api/mcp/meta").then(setMeta).catch(() => null);
  }, []);

  async function changePassword() {
    if (saving) return;
    if (next.length < 12) {
      toast.error("新密码至少 12 个字符");
      return;
    }
    if (next !== confirm) {
      toast.error("两次输入的新密码不一致");
      return;
    }
    setSaving(true);
    try {
      await api("/api/auth/password", { method: "POST", body: { current, next } });
      toast.success("密码已更新，请使用新密码重新登录");
      onLogout();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "修改密码失败");
    } finally {
      setSaving(false);
    }
  }

  return (
    <PageContainer>
      <PageHeader title="系统设置" description="管理当前账号、外观主题与服务信息。控制台登录账号与 MCP 调用主体相互独立。" />
      <div className="grid gap-4 xl:grid-cols-[1fr_1fr]">
        <div className="space-y-4">
          <SectionCard title="外观主题" description="主题偏好保存在当前浏览器中，并同步用于流程画布、血缘图谱与代码视图。">
            <div className="grid gap-2 sm:grid-cols-3">
              {(
                [
                  ["system", "跟随系统", "随操作系统自动切换", Monitor],
                  ["light", "浅色", "雾蓝底色与青绿主色", Sun],
                  ["dark", "深色", "深蓝石板底色", Moon],
                ] as const
              ).map(([value, title, desc, Icon]) => (
                <button key={value} type="button" onClick={() => setPreference(value)}
                  className={`flex items-start gap-2 rounded-md border p-3 text-left transition-colors ${preference === value ? "border-primary bg-primary/8" : "border-border hover:bg-muted/40"}`}>
                  <Icon className={`mt-0.5 size-4 shrink-0 ${preference === value ? "text-primary" : "text-muted-foreground"}`} />
                  <div>
                    <div className="text-xs font-medium">{title}</div>
                    <div className="mt-0.5 text-[10px] leading-relaxed text-muted-foreground">{desc}</div>
                  </div>
                </button>
              ))}
            </div>
            <p className="mt-2.5 text-[11px] text-muted-foreground">当前生效：{resolved === "dark" ? "深色" : "浅色"}</p>
          </SectionCard>

          <SectionCard title="账号信息" description="当前控制台会话使用 HttpOnly Cookie 保存，退出或修改密码后会话失效。">
            <dl className="grid gap-2 text-xs sm:grid-cols-2">
              <div className="rounded-md border border-border bg-muted/25 px-3 py-2">
                <dt className="text-[10px] text-muted-foreground">用户名</dt>
                <dd className="mt-0.5 font-mono text-[11px] font-medium">{user.name}</dd>
              </div>
              <div className="rounded-md border border-border bg-muted/25 px-3 py-2">
                <dt className="text-[10px] text-muted-foreground">角色</dt>
                <dd className="mt-0.5"><Badge variant="outline">{roleLabel[user.role] ?? user.role}</Badge></dd>
              </div>
            </dl>
            <div className="mt-3">
              <Button variant="outline" size="sm" onClick={onLogout}>
                <LogOut className="size-3.5" /> 退出登录
              </Button>
            </div>
          </SectionCard>
        </div>

        <div className="space-y-4">
          <SectionCard title="修改登录密码" description="密码至少 12 个字符。修改成功后所有控制台会话将失效，需要重新登录。">
            <div className="space-y-3">
              <Field label="当前密码" htmlFor="pwd-current">
                <Input id="pwd-current" type="password" autoComplete="current-password" value={current} onChange={(e) => setCurrent(e.target.value)} />
              </Field>
              <Field label="新密码" htmlFor="pwd-next">
                <Input id="pwd-next" type="password" autoComplete="new-password" value={next} onChange={(e) => setNext(e.target.value)} placeholder="至少 12 个字符" />
              </Field>
              <Field label="确认新密码" htmlFor="pwd-confirm">
                <Input id="pwd-confirm" type="password" autoComplete="new-password" value={confirm} onChange={(e) => setConfirm(e.target.value)} />
              </Field>
              <Button size="sm" disabled={saving || !current || !next} onClick={() => void changePassword()}>
                <LockKeyhole className="size-3.5" /> {saving ? "正在更新…" : "更新密码"}
              </Button>
            </div>
          </SectionCard>

          <SectionCard title="关于 Provid MCP" description="统一数据查询、业务动作与文件导入的企业级 MCP 网关。">
            <div className="flex items-center gap-3">
              <span className="flex size-9 items-center justify-center rounded-lg bg-primary text-primary-foreground">
                <Waypoints className="size-4.5" />
              </span>
              <div>
                <div className="text-sm font-semibold">Provid MCP</div>
                <div className="text-[11px] text-muted-foreground">版本 0.1.0 · Apache-2.0</div>
              </div>
            </div>
            <dl className="mt-3 grid gap-2 text-xs sm:grid-cols-2">
              <div className="rounded-md border border-border bg-muted/25 px-3 py-2">
                <dt className="text-[10px] text-muted-foreground">控制面状态</dt>
                <dd className="mt-0.5 text-[11px]">本地 SQLite（WAL）单实例</dd>
              </div>
              <div className="rounded-md border border-border bg-muted/25 px-3 py-2">
                <dt className="text-[10px] text-muted-foreground">对外协议</dt>
                <dd className="mt-0.5 text-[11px]">/mcp · Streamable HTTP · 16 工具</dd>
              </div>
              <div className="rounded-md border border-border bg-muted/25 px-3 py-2">
                <dt className="text-[10px] text-muted-foreground">访问认证</dt>
                <dd className="mt-0.5 text-[11px]">OAuth 2.0（PKCE）与个人访问密钥</dd>
              </div>
              <div className="rounded-md border border-border bg-muted/25 px-3 py-2">
                <dt className="text-[10px] text-muted-foreground">外部数据源</dt>
                <dd className="mt-0.5 text-[11px]">PostgreSQL · MySQL/MariaDB · Doris</dd>
              </div>
            </dl>
            {meta ? (
              <div className="mt-3 rounded-md border border-border bg-muted/25 px-3 py-2 text-[11px] text-muted-foreground">
                <ShieldCheck className="mr-1 inline size-3.5 text-primary" />
                MCP 地址：<code className="font-mono text-foreground">{meta.mcpUrl}</code>
                {meta.oauthEnabled ? " · OAuth 授权码已启用" : " · OAuth 待配置（可在环境变量设置回调地址）"}
              </div>
            ) : null}
            {meta ? <JsonBlock value={{ issuer: meta.issuer, clientId: meta.clientId, redirectUri: meta.redirectUri || "未配置" }} className="mt-2 max-h-32" /> : null}
          </SectionCard>
          <div className="flex items-start gap-2 rounded-md border border-border bg-muted/25 px-3 py-2.5 text-[11px] leading-relaxed text-muted-foreground">
            <Info className="mt-0.5 size-3.5 shrink-0" />
            <span>本版本为全新一体化设计，不提供旧版双仓库状态迁移。升级或部署前请备份 SQLite 状态文件与对应主密钥；主密钥错误时启动会拒绝解密并保留原密文。</span>
          </div>
        </div>
      </div>
    </PageContainer>
  );
}
