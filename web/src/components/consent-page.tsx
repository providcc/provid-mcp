import { useState, type FormEvent } from "react";
import { KeyRound, Loader2, ShieldCheck, Waypoints } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Card, CardContent } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Badge } from "@/components/ui/badge";

type Grant = {
  subject: string;
  flows: string[];
  templates: string[];
  permissions: string[];
  scopes: string[];
  scope: string;
  client: string;
  redirect: string;
  issuer: string;
};

const scopeLabel: Record<string, string> = {
  "mcp:read": "读取与预演",
  "mcp:sql": "明细 SQL 查询",
  "mcp:write": "正式写入与提交导入",
};

export function ConsentPage() {
  const [grant, setGrant] = useState<Grant | null>(null);
  const [key, setKey] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const params = new URLSearchParams(window.location.search);

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      const res = await fetch("/oauth/authorize", {
        method: "POST",
        credentials: "omit",
        headers: { Authorization: "Bearer " + key.trim(), "Content-Type": "application/json" },
        body: JSON.stringify({ ...Object.fromEntries(params), approve: grant ? "yes" : "no" }),
      });
      if (!res.ok) {
        setError(res.status === 401 ? "个人访问密钥无效或已被吊销。" : "授权请求无效，请返回客户端重新连接。");
        return;
      }
      const result = await res.json();
      if (grant) {
        setKey("");
        window.location.replace(result.location);
      } else {
        setGrant(result);
      }
    } catch {
      setError("暂时无法连接授权服务，请稍后重试。");
    } finally {
      setBusy(false);
    }
  }

  function cancel() {
    setKey("");
    if (!grant) return window.location.replace("/");
    const url = new URL(grant.redirect);
    url.searchParams.set("iss", grant.issuer);
    url.searchParams.set("error", "access_denied");
    url.searchParams.set("state", params.get("state") ?? "");
    window.location.replace(url.toString());
  }

  const requestedScopes = (grant?.scope ?? params.get("scope") ?? "mcp:read").split(" ").filter(Boolean);

  return (
    <main className="relative flex min-h-dvh items-center justify-center bg-background px-4 py-10">
      <div className="pointer-events-none absolute inset-0 bg-[radial-gradient(circle_at_20%_10%,color-mix(in_oklab,var(--primary)_14%,transparent),transparent_45%)]" />
      <Card className="relative z-10 w-full max-w-md shadow-xl">
        <div className="h-1 w-full bg-gradient-to-r from-primary to-[var(--info)]" />
        <CardContent className="p-6">
          <div className="mb-4 flex items-center gap-3">
            <span className="flex size-9 items-center justify-center rounded-lg bg-primary text-primary-foreground">
              <Waypoints className="size-4.5" aria-hidden="true" />
            </span>
            <div>
              <div className="text-sm font-semibold">Provid MCP</div>
              <div className="text-[11px] text-muted-foreground">OAuth 2.0 授权确认</div>
            </div>
          </div>
          <h1 className="text-base font-semibold">授权 MCP 客户端</h1>
          {grant ? (
            <>
              <p className="mt-1 text-xs leading-relaxed text-muted-foreground">
                请核对以下授权信息。授权后，客户端可按这些权限代表该业务主体调用工具。
              </p>
              <dl className="mt-4 grid grid-cols-[76px_1fr] gap-x-3 gap-y-2 rounded-md border border-border bg-muted/35 p-3 text-xs">
                <dt className="text-muted-foreground">客户端</dt>
                <dd className="break-all">{grant.client}</dd>
                <dt className="text-muted-foreground">回调地址</dt>
                <dd className="break-all">{grant.redirect}</dd>
                <dt className="text-muted-foreground">业务主体</dt>
                <dd className="font-medium">{grant.subject}</dd>
                <dt className="text-muted-foreground">授权范围</dt>
                <dd className="flex flex-wrap gap-1">
                  {requestedScopes.map((s) => (
                    <Badge key={s} variant="default">
                      {scopeLabel[s] ?? s}
                    </Badge>
                  ))}
                </dd>
                {grant.flows.length > 0 ? (
                  <>
                    <dt className="text-muted-foreground">流程</dt>
                    <dd className="break-all">{grant.flows.join("、")}</dd>
                  </>
                ) : null}
                {grant.templates.length > 0 ? (
                  <>
                    <dt className="text-muted-foreground">导入模板</dt>
                    <dd className="break-all">{grant.templates.join("、")}</dd>
                  </>
                ) : null}
              </dl>
            </>
          ) : (
            <>
              <p className="mt-1 text-xs leading-relaxed text-muted-foreground">
                请验证个人访问密钥，然后核对本次授权范围。请勿把密钥发送到对话中。
              </p>
              <div className="mt-4 space-y-1.5">
                <Label htmlFor="consent-key">个人访问密钥</Label>
                <Input
                  id="consent-key"
                  type="password"
                  autoComplete="off"
                  value={key}
                  onChange={(e) => setKey(e.target.value)}
                  placeholder="pmk_live_..."
                  required
                />
              </div>
            </>
          )}
          {error ? (
            <p className="mt-3 rounded-md border border-destructive/25 bg-destructive/8 px-2.5 py-2 text-xs text-destructive" role="alert">
              {error}
            </p>
          ) : null}
          <form className="mt-4 space-y-2" onSubmit={submit}>
            <Button type="submit" className="w-full" disabled={busy}>
              {busy ? <Loader2 className="size-4 animate-spin" /> : grant ? <ShieldCheck className="size-4" /> : <KeyRound className="size-4" />}
              {grant ? "同意授权" : "核对权限"}
            </Button>
            <Button type="button" variant="outline" className="w-full" disabled={busy} onClick={cancel}>
              取消授权
            </Button>
          </form>
        </CardContent>
      </Card>
    </main>
  );
}
