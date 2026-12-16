import { useState, type FormEvent } from "react";
import { Loader2, LockKeyhole, Moon, Sun, Waypoints } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Card, CardContent } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { api } from "@/lib/api";
import { useTheme } from "@/lib/theme";
import type { UserInfo } from "@/types";

export function LoginPage({ onSuccess }: { onSuccess: () => void }) {
  const { resolved, toggle } = useTheme();
  const [username, setUsername] = useState("admin");
  const [password, setPassword] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      await api<{ user: UserInfo }>("/api/auth/login", {
        method: "POST",
        body: { username: username.trim() || "admin", password },
      });
      onSuccess();
    } catch (err) {
      setError(err instanceof Error ? err.message : "登录失败，请稍后重试");
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="relative flex min-h-dvh items-center justify-center bg-background px-4 py-10">
      <div className="pointer-events-none absolute inset-0 bg-[radial-gradient(circle_at_20%_10%,color-mix(in_oklab,var(--primary)_14%,transparent),transparent_45%),radial-gradient(circle_at_85%_85%,color-mix(in_oklab,var(--info)_10%,transparent),transparent_45%)]" />
      <button
        type="button"
        className="absolute right-4 top-4 inline-flex size-8 items-center justify-center rounded-md border border-border bg-card text-muted-foreground shadow-sm hover:text-foreground"
        onClick={toggle}
        aria-label={resolved === "dark" ? "切换浅色主题" : "切换深色主题"}
      >
        {resolved === "dark" ? <Sun className="size-4" /> : <Moon className="size-4" />}
      </button>
      <Card className="relative z-10 w-full max-w-sm overflow-hidden shadow-xl">
        <div className="h-1 w-full bg-gradient-to-r from-primary via-primary/70 to-[var(--info)]" />
        <CardContent className="p-6">
          <div className="mb-5 flex items-center gap-3">
            <span className="flex size-10 items-center justify-center rounded-lg bg-primary text-primary-foreground shadow-sm">
              <Waypoints className="size-5" aria-hidden="true" />
            </span>
            <div>
              <div className="text-sm font-semibold tracking-tight">Provid MCP</div>
              <div className="text-[11px] text-muted-foreground">统一数据与业务动作控制台</div>
            </div>
          </div>
          <h1 className="text-lg font-semibold tracking-tight">登录控制台</h1>
          <p className="mt-1 text-xs leading-relaxed text-muted-foreground">
            管理数据查询授权、业务流程、人工审批、文件导入与统一审计。
          </p>
          <form className="mt-5 space-y-3.5" onSubmit={submit}>
            <div className="space-y-1.5">
              <Label htmlFor="login-username">用户名</Label>
              <Input
                id="login-username"
                autoComplete="username"
                value={username}
                onChange={(e) => setUsername(e.target.value)}
                placeholder="admin"
                required
              />
            </div>
            <div className="space-y-1.5">
              <Label htmlFor="login-password">密码</Label>
              <Input
                id="login-password"
                type="password"
                autoComplete="current-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="请输入管理员密码"
                required
                autoFocus
              />
            </div>
            {error ? (
              <p className="rounded-md border border-destructive/25 bg-destructive/8 px-2.5 py-2 text-xs text-destructive" role="alert">
                {error}
              </p>
            ) : null}
            <Button type="submit" className="w-full" disabled={busy}>
              {busy ? <Loader2 className="size-4 animate-spin" /> : <LockKeyhole className="size-4" />}
              {busy ? "正在登录…" : "登录"}
            </Button>
          </form>
          <p className="mt-4 flex items-center gap-1.5 text-[11px] text-muted-foreground">
            <LockKeyhole className="size-3" aria-hidden="true" />
            会话使用 HttpOnly Cookie，仅限本机或受信任网络访问。
          </p>
        </CardContent>
      </Card>
    </main>
  );
}
