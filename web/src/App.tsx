import { useCallback, useEffect, useState } from "react";
import { Loader2 } from "lucide-react";
import { RouterProvider, useRouter } from "@/lib/router";
import { ThemeProvider, useTheme } from "@/lib/theme";
import { api, onUnauthorized } from "@/lib/api";
import { Toaster } from "sonner";
import { AppShell } from "@/components/app-shell";
import { LoginPage } from "@/components/login-page";
import { ConsentPage } from "@/components/consent-page";
import { OverviewPage } from "@/pages/overview";
import { McpGuidePage } from "@/pages/mcp-guide";
import { SubjectsPage } from "@/pages/subjects";
import { KeysPage } from "@/pages/keys";
import { UsersDirectoryPage } from "@/pages/users-directory";
import { DataSourcesPage } from "@/pages/data-sources";
import { DataCatalogPage } from "@/pages/data-catalog";
import { DataLineagePage } from "@/pages/data-lineage";
import { DataPoliciesPage } from "@/pages/data-policies";
import { FlowsPage } from "@/pages/flows";
import { StudioPage } from "@/pages/studio";
import { ConnectionsPage } from "@/pages/connections";
import { ApprovalsPage } from "@/pages/approvals";
import { ExecutionsPage } from "@/pages/executions";
import { ImportsPage } from "@/pages/imports";
import { AuditPage } from "@/pages/audit";
import { SettingsPage } from "@/pages/settings";
import type { Overview, UserInfo } from "@/types";

type AuthState = "checking" | "authed" | "guest";

function ConsoleShell({
  user,
  overview,
  refreshShell,
  onLogout,
}: {
  user: UserInfo;
  overview: Overview | null;
  refreshShell: () => void;
  onLogout: () => void;
}) {
  const { route } = useRouter();
  let page;
  switch (route.name) {
    case "mcp":
      page = <McpGuidePage />;
      break;
    case "subjects":
      page = <SubjectsPage onChanged={refreshShell} />;
      break;
    case "keys":
      page = <KeysPage onChanged={refreshShell} />;
      break;
    case "users":
      page = <UsersDirectoryPage />;
      break;
    case "sources":
      page = <DataSourcesPage />;
      break;
    case "catalog":
      page = <DataCatalogPage />;
      break;
    case "lineage":
      page = <DataLineagePage />;
      break;
    case "policies":
      page = <DataPoliciesPage onChanged={refreshShell} />;
      break;
    case "flows":
      page = <FlowsPage onChanged={refreshShell} />;
      break;
    case "studio":
      page = <StudioPage key={route.flowId} flowId={route.flowId} onChanged={refreshShell} />;
      break;
    case "connections":
      page = <ConnectionsPage onChanged={refreshShell} />;
      break;
    case "approvals":
      page = <ApprovalsPage onChanged={refreshShell} />;
      break;
    case "executions":
      page = <ExecutionsPage />;
      break;
    case "imports":
      page = <ImportsPage onChanged={refreshShell} />;
      break;
    case "audit":
      page = <AuditPage />;
      break;
    case "settings":
      page = <SettingsPage user={user} onLogout={onLogout} />;
      break;
    default:
      page = <OverviewPage overview={overview} onChanged={refreshShell} />;
  }
  return (
    <AppShell user={user} overview={overview} onLogout={onLogout}>
      {page}
    </AppShell>
  );
}

function ConsoleApp() {
  const [auth, setAuth] = useState<AuthState>("checking");
  const [user, setUser] = useState<UserInfo | null>(null);
  const [overview, setOverview] = useState<Overview | null>(null);

  const refreshShell = useCallback(async () => {
    try {
      setOverview(await api<Overview>("/api/overview"));
    } catch {
      /* 401 handled by unauthorized handler; page-level calls surface errors via toast */
    }
  }, []);

  const checkAuth = useCallback(async () => {
    try {
      const me = await api<{ user: UserInfo | null }>("/api/auth/me");
      if (!me.user) {
        setUser(null);
        setAuth("guest");
        return;
      }
      setUser(me.user);
      setAuth("authed");
      await refreshShell();
    } catch {
      setAuth("guest");
    }
  }, [refreshShell]);

  useEffect(() => {
    onUnauthorized(() => setAuth("guest"));
    void checkAuth();
    return () => onUnauthorized(null);
  }, [checkAuth]);

  const logout = useCallback(async () => {
    try {
      await api("/api/auth/logout", { method: "POST" });
    } catch {
      /* ignore */
    }
    setUser(null);
    setOverview(null);
    setAuth("guest");
  }, []);

  if (auth === "checking") {
    return (
      <div className="flex min-h-dvh items-center justify-center gap-2 bg-background text-xs text-muted-foreground" role="status" aria-live="polite">
        <Loader2 className="size-4 animate-spin" />
        正在验证会话…
      </div>
    );
  }
  if (auth === "guest" || !user) return <LoginPage onSuccess={() => void checkAuth()} />;

  return (
    <RouterProvider>
      <ConsoleShell user={user} overview={overview} refreshShell={refreshShell} onLogout={logout} />
    </RouterProvider>
  );
}

function Root() {
  const { resolved } = useTheme();
  const consent = new URLSearchParams(window.location.search).get("consent") === "1";
  return (
    <>
      {consent ? <ConsentPage /> : <ConsoleApp />}
      <Toaster richColors position="top-right" theme={resolved === "dark" ? "dark" : "light"} />
    </>
  );
}

export default function App() {
  return (
    <ThemeProvider>
      <Root />
    </ThemeProvider>
  );
}
