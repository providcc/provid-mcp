import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from "react";

export type PageName =
  | "overview"
  | "mcp"
  | "subjects"
  | "keys"
  | "users"
  | "sources"
  | "catalog"
  | "lineage"
  | "policies"
  | "flows"
  | "studio"
  | "connections"
  | "approvals"
  | "executions"
  | "imports"
  | "audit"
  | "settings";

export type Route = { name: PageName; flowId?: string };

const SIMPLE: Record<string, PageName> = {
  "": "overview",
  "overview": "overview",
  "mcp": "mcp",
  "subjects": "subjects",
  "keys": "keys",
  "users": "users",
  "data/sources": "sources",
  "data/catalog": "catalog",
  "data/lineage": "lineage",
  "data/policies": "policies",
  "flows": "flows",
  "connections": "connections",
  "approvals": "approvals",
  "executions": "executions",
  "imports": "imports",
  "audit": "audit",
  "settings": "settings",
};

export function parseHash(hash: string): Route {
  const clean = hash.replace(/^#\/?/, "").replace(/\/+$/, "");
  const [first, second] = clean.split("/");
  if (first === "studio" && second) return { name: "studio", flowId: decodeURIComponent(second) };
  if (first === "data" && second) {
    const mapped = SIMPLE[`data/${second}`];
    if (mapped) return { name: mapped };
  }
  return { name: SIMPLE[first] ?? "overview" };
}

type RouterValue = { route: Route; navigate: (to: string) => void };
const RouterContext = createContext<RouterValue>({ route: { name: "overview" }, navigate: () => {} });

export function RouterProvider({ children }: { children: ReactNode }) {
  const [route, setRoute] = useState<Route>(() => parseHash(window.location.hash));

  useEffect(() => {
    const onHash = () => setRoute(parseHash(window.location.hash));
    window.addEventListener("hashchange", onHash);
    if (!window.location.hash) window.history.replaceState(null, "", "#/overview");
    return () => window.removeEventListener("hashchange", onHash);
  }, []);

  const navigate = useCallback((to: string) => {
    const target = to.startsWith("/") ? to : `/${to}`;
    if (window.location.hash === `#${target}`) return;
    window.location.hash = target;
  }, []);

  return <RouterContext.Provider value={{ route, navigate }}>{children}</RouterContext.Provider>;
}

export function useRouter() {
  return useContext(RouterContext);
}
