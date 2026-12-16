import { useEffect, useMemo, useState, type ReactNode } from "react";
import { useRouter, type PageName } from "@/lib/router";
import { useTheme } from "@/lib/theme";
import { cn } from "@/lib/utils";
import {
  Activity,
  Cable,
  ChevronDown,
  ClipboardCheck,
  Command,
  Database,
  GitFork,
  KeyRound,
  LayoutDashboard,
  LibraryBig,
  LogOut,
  Menu,
  Moon,
  Plug,
  ScrollText,
  Search,
  Settings2,
  Shield,
  ShieldCheck,
  Sun,
  Upload,
  UserRound,
  UsersRound,
  Waypoints,
  Workflow,
  type LucideIcon,
} from "lucide-react";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { Input } from "@/components/ui/input";
import { Sheet, SheetContent, SheetDescription, SheetTitle } from "@/components/ui/sheet";
import { Badge } from "@/components/ui/badge";
import type { Overview, UserInfo } from "@/types";

type NavItem = { route: PageName; label: string; path: string; icon: LucideIcon };
type NavGroup = { title: string; items: NavItem[] };

export const NAV_GROUPS: NavGroup[] = [
  {
    title: "概览与接入",
    items: [
      { route: "overview", label: "工作台", path: "/overview", icon: LayoutDashboard },
      { route: "mcp", label: "MCP 接入指南", path: "/mcp", icon: Plug },
    ],
  },
  {
    title: "身份与权限",
    items: [
      { route: "subjects", label: "主体与权限", path: "/subjects", icon: ShieldCheck },
      { route: "keys", label: "个人密钥", path: "/keys", icon: KeyRound },
      { route: "users", label: "用户与目录", path: "/users", icon: UsersRound },
    ],
  },
  {
    title: "数据查询",
    items: [
      { route: "sources", label: "数据源管理", path: "/data/sources", icon: Database },
      { route: "catalog", label: "目录与指标", path: "/data/catalog", icon: LibraryBig },
      { route: "lineage", label: "血缘图谱", path: "/data/lineage", icon: GitFork },
      { route: "policies", label: "访问策略", path: "/data/policies", icon: Shield },
    ],
  },
  {
    title: "业务动作",
    items: [
      { route: "flows", label: "流程管理", path: "/flows", icon: Workflow },
      { route: "connections", label: "下游连接", path: "/connections", icon: Cable },
      { route: "approvals", label: "审批中心", path: "/approvals", icon: ClipboardCheck },
      { route: "executions", label: "执行记录", path: "/executions", icon: Activity },
      { route: "imports", label: "文件导入", path: "/imports", icon: Upload },
    ],
  },
  {
    title: "治理与系统",
    items: [
      { route: "audit", label: "审计日志", path: "/audit", icon: ScrollText },
      { route: "settings", label: "系统设置", path: "/settings", icon: Settings2 },
    ],
  },
];

export const PAGE_TITLES: Record<PageName, string> = {
  overview: "工作台",
  mcp: "MCP 接入指南",
  subjects: "主体与权限",
  keys: "个人密钥",
  users: "用户与目录",
  sources: "数据源管理",
  catalog: "目录与指标",
  lineage: "血缘图谱",
  policies: "访问策略",
  flows: "流程管理",
  studio: "流程编排",
  connections: "下游连接",
  approvals: "审批中心",
  executions: "执行记录",
  imports: "文件导入",
  audit: "审计日志",
  settings: "系统设置",
};

export function BrandMark({ compact = false }: { compact?: boolean }) {
  return (
    <div className="flex items-center gap-2.5">
      <span className="flex size-8 shrink-0 items-center justify-center rounded-lg bg-primary text-primary-foreground shadow-sm">
        <Waypoints className="size-4" aria-hidden="true" />
      </span>
      {!compact ? (
        <div className="min-w-0">
          <div className="text-sm font-semibold leading-tight tracking-tight">Provid MCP</div>
          <div className="truncate text-[10px] text-muted-foreground">统一数据与业务动作</div>
        </div>
      ) : null}
    </div>
  );
}

function SidebarContent({
  routeName,
  pendingApprovals,
  onNavigate,
}: {
  routeName: PageName;
  pendingApprovals?: number;
  onNavigate?: () => void;
}) {
  return (
    <div className="flex h-full flex-col">
      <div className="flex h-14 items-center border-b border-border px-4">
        <BrandMark />
      </div>
      <nav className="flex-1 space-y-4 overflow-y-auto px-2.5 py-3" aria-label="主导航">
        {NAV_GROUPS.map((group) => (
          <div key={group.title}>
            <div className="mb-1 px-2 text-[10px] font-medium uppercase tracking-wider text-muted-foreground/75">
              {group.title}
            </div>
            <div className="space-y-0.5">
              {group.items.map((item) => {
                const Icon = item.icon;
                const active = routeName === item.route || (item.route === "flows" && routeName === "studio");
                return (
                  <a
                    key={item.route}
                    href={`#${item.path}`}
                    onClick={onNavigate}
                    aria-current={active ? "page" : undefined}
                    className={cn(
                      "group flex items-center gap-2.5 rounded-md px-2.5 py-1.5 text-xs font-medium transition-colors",
                      active
                        ? "bg-primary/12 text-primary"
                        : "text-muted-foreground hover:bg-secondary hover:text-foreground",
                    )}
                  >
                    <Icon className={cn("size-4 shrink-0", active ? "text-primary" : "text-muted-foreground group-hover:text-foreground")} aria-hidden="true" />
                    <span className="min-w-0 flex-1 truncate">{item.label}</span>
                    {item.route === "approvals" && pendingApprovals ? (
                      <Badge variant="warning" className="px-1.5 py-0 text-[10px]">
                        {pendingApprovals > 99 ? "99+" : pendingApprovals}
                      </Badge>
                    ) : null}
                  </a>
                );
              })}
            </div>
          </div>
        ))}
      </nav>
      <div className="border-t border-border px-4 py-3 text-[10px] leading-relaxed text-muted-foreground">
        单一 /mcp 入口 · OAuth 2.0 · SQLite 状态
        <div className="mt-0.5 font-mono">v0.1.0</div>
      </div>
    </div>
  );
}

function CommandPalette({ open, onClose, routeName, pendingApprovals }: { open: boolean; onClose: () => void; routeName: PageName; pendingApprovals?: number }) {
  const [query, setQuery] = useState("");
  const items = useMemo(() => {
    const all = NAV_GROUPS.flatMap((g) => g.items.map((item) => ({ ...item, group: g.title })));
    const q = query.trim().toLowerCase();
    if (!q) return all;
    return all.filter((item) => item.label.toLowerCase().includes(q) || item.path.toLowerCase().includes(q) || item.group.includes(q));
  }, [query]);

  useEffect(() => {
    if (!open) setQuery("");
  }, [open]);

  return (
    <Dialog open={open} onOpenChange={(v) => !v && onClose()}>
      <DialogContent className="max-w-lg">
        <DialogHeader>
          <DialogTitle>快速导航</DialogTitle>
          <DialogDescription>跳转到控制台页面。按 Ctrl / ⌘ + K 可随时打开。</DialogDescription>
        </DialogHeader>
        <div className="px-5 pb-2">
          <div className="relative">
            <Search className="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-muted-foreground" />
            <Input autoFocus value={query} onChange={(e) => setQuery(e.target.value)} placeholder="搜索页面名称或路径" className="pl-8" />
          </div>
        </div>
        <div className="max-h-[320px] overflow-y-auto px-3 pb-3">
          {items.length === 0 ? (
            <p className="px-2 py-6 text-center text-xs text-muted-foreground">没有匹配的页面</p>
          ) : (
            <div className="space-y-0.5">
              {items.map((item) => {
                const Icon = item.icon;
                const active = routeName === item.route || (item.route === "flows" && routeName === "studio");
                return (
                  <a
                    key={item.route}
                    href={`#${item.path}`}
                    onClick={onClose}
                    className={cn(
                      "flex items-center gap-2.5 rounded-md px-2.5 py-2 text-xs transition-colors",
                      active ? "bg-primary/12 text-primary" : "hover:bg-secondary",
                    )}
                  >
                    <Icon className="size-4 shrink-0" aria-hidden="true" />
                    <span className="flex-1">{item.label}</span>
                    <span className="text-[10px] text-muted-foreground">{item.group}</span>
                    {item.route === "approvals" && pendingApprovals ? <Badge variant="warning">{pendingApprovals}</Badge> : null}
                  </a>
                );
              })}
            </div>
          )}
        </div>
      </DialogContent>
    </Dialog>
  );
}

export function AppShell({
  user,
  overview,
  onLogout,
  children,
}: {
  user: UserInfo;
  overview: Overview | null;
  onLogout: () => void;
  children: ReactNode;
}) {
  const { route } = useRouter();
  const { preference, resolved, setPreference, toggle } = useTheme();
  const [mobileOpen, setMobileOpen] = useState(false);
  const [commandOpen, setCommandOpen] = useState(false);
  const pending = overview?.pendingApprovals ?? 0;

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        setCommandOpen((v) => !v);
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const title = PAGE_TITLES[route.name];

  return (
    <div className="min-h-dvh bg-background text-foreground">
      <a
        href="#main-content"
        className="sr-only focus:not-sr-only focus:fixed focus:left-3 focus:top-3 focus:z-[100] focus:rounded-md focus:bg-primary focus:px-3 focus:py-2 focus:text-xs focus:text-primary-foreground"
        onClick={(e) => {
          e.preventDefault();
          document.getElementById("main-content")?.focus();
        }}
      >
        跳到主要内容
      </a>
      <aside className="fixed inset-y-0 left-0 z-30 hidden w-[236px] border-r border-border bg-sidebar md:block">
        <SidebarContent routeName={route.name} pendingApprovals={pending} />
      </aside>
      <Sheet open={mobileOpen} onOpenChange={setMobileOpen}>
        <SheetContent className="p-0">
          <SheetTitle className="sr-only">导航菜单</SheetTitle>
          <SheetDescription className="sr-only">控制台主导航</SheetDescription>
          <SidebarContent routeName={route.name} pendingApprovals={pending} onNavigate={() => setMobileOpen(false)} />
        </SheetContent>
      </Sheet>
      <div className="flex min-h-dvh flex-col md:pl-[236px]">
        <header className="sticky top-0 z-20 flex h-14 shrink-0 items-center gap-2 border-b border-border bg-background/88 px-3 backdrop-blur md:px-4">
          <Button variant="ghost" size="icon" className="md:hidden" aria-label="打开导航菜单" onClick={() => setMobileOpen(true)}>
            <Menu className="size-4.5" />
          </Button>
          <div className="min-w-0 flex-1">
            <div className="truncate text-sm font-semibold tracking-tight">{title}</div>
            <div className="hidden text-[10px] text-muted-foreground sm:block">
              Provid MCP · {route.name === "studio" ? "横向流程编排与预演" : "统一数据授权、业务动作与审计"}
            </div>
          </div>
          <button
            type="button"
            onClick={() => setCommandOpen(true)}
            className="hidden h-8 w-52 items-center gap-2 rounded-md border border-border bg-card px-2.5 text-left text-xs text-muted-foreground shadow-xs transition-colors hover:text-foreground lg:flex"
            aria-label="打开快速导航"
          >
            <Search className="size-3.5" />
            <span className="flex-1 truncate">搜索页面</span>
            <kbd className="flex items-center gap-0.5 rounded border border-border bg-muted px-1 py-0.5 font-mono text-[10px]">
              <Command className="size-2.5" />K
            </kbd>
          </button>
          <Button variant="ghost" size="icon" onClick={toggle} aria-label={resolved === "dark" ? "切换浅色主题" : "切换深色主题"} title="切换主题">
            {resolved === "dark" ? <Sun className="size-4" /> : <Moon className="size-4" />}
          </Button>
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <Button variant="outline" size="sm" className="gap-1.5 px-2">
                <UserRound className="size-3.5" />
                <span className="max-w-24 truncate">{user.name}</span>
                <ChevronDown className="size-3 opacity-60" />
              </Button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end" className="w-48">
              <DropdownMenuLabel>
                <div className="text-xs font-medium text-foreground">{user.name}</div>
                <div className="text-[10px] font-normal text-muted-foreground">{user.role === "admin" ? "管理员" : user.role}</div>
              </DropdownMenuLabel>
              <DropdownMenuSeparator />
              <DropdownMenuLabel className="text-[10px]">外观主题</DropdownMenuLabel>
              {(
                [
                  ["system", "跟随系统"],
                  ["light", "浅色"],
                  ["dark", "深色"],
                ] as const
              ).map(([value, label]) => (
                <DropdownMenuItem key={value} onSelect={() => setPreference(value)}>
                  <span className={cn("size-1.5 rounded-full", preference === value ? "bg-primary" : "bg-transparent")} />
                  {label}
                </DropdownMenuItem>
              ))}
              <DropdownMenuSeparator />
              <DropdownMenuItem onSelect={() => (window.location.hash = "#/settings")}>系统设置</DropdownMenuItem>
              <DropdownMenuItem className="text-destructive focus:bg-destructive/10 focus:text-destructive" onSelect={onLogout}>
                <LogOut className="size-3.5" />
                退出登录
              </DropdownMenuItem>
            </DropdownMenuContent>
          </DropdownMenu>
        </header>
        <main id="main-content" tabIndex={-1} className="flex-1 focus:outline-none">
          {children}
        </main>
      </div>
      <CommandPalette open={commandOpen} onClose={() => setCommandOpen(false)} routeName={route.name} pendingApprovals={pending} />
    </div>
  );
}
