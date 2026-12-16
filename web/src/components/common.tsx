import type { ReactNode } from "react";
import { Loader2, Inbox, type LucideIcon } from "lucide-react";
import { Badge, type BadgeProps } from "@/components/ui/badge";
import { Card } from "@/components/ui/card";
import { cn } from "@/lib/utils";

export function PageContainer({ children, className }: { children: ReactNode; className?: string }) {
  return <div className={cn("mx-auto flex w-full max-w-[1600px] flex-col gap-4 p-4 md:p-5", className)}>{children}</div>;
}

export function PageHeader({
  title,
  description,
  actions,
}: {
  title?: string;
  description?: string;
  actions?: ReactNode;
}) {
  return (
    <div className="flex flex-wrap items-start justify-between gap-3">
      <div className="min-w-0">
        {title ? <h1 className="text-base font-semibold tracking-tight">{title}</h1> : null}
        {description ? <p className="mt-0.5 text-xs text-muted-foreground">{description}</p> : null}
      </div>
      {actions ? <div className="flex flex-wrap items-center gap-2">{actions}</div> : null}
    </div>
  );
}

export function StatCard({
  label,
  value,
  hint,
  icon: Icon,
  tone = "primary",
}: {
  label: string;
  value: ReactNode;
  hint?: string;
  icon?: LucideIcon;
  tone?: "primary" | "success" | "warning" | "info" | "destructive";
}) {
  const toneClass = {
    primary: "bg-primary/10 text-primary",
    success: "bg-[var(--success-soft)] text-[var(--success)]",
    warning: "bg-[var(--warning-soft)] text-[var(--warning)]",
    info: "bg-[var(--info-soft)] text-[var(--info)]",
    destructive: "bg-destructive/10 text-destructive",
  }[tone];
  return (
    <Card className="flex items-start justify-between gap-3 p-3.5">
      <div className="min-w-0">
        <div className="text-[11px] font-medium text-muted-foreground">{label}</div>
        <div className="mt-1 text-xl font-semibold tracking-tight tabular-nums">{value}</div>
        {hint ? <div className="mt-1 truncate text-[11px] text-muted-foreground">{hint}</div> : null}
      </div>
      {Icon ? (
        <span className={cn("flex size-8 shrink-0 items-center justify-center rounded-md", toneClass)}>
          <Icon className="size-4" aria-hidden="true" />
        </span>
      ) : null}
    </Card>
  );
}

export function EmptyState({
  icon: Icon = Inbox,
  title,
  description,
  action,
}: {
  icon?: LucideIcon;
  title: string;
  description?: string;
  action?: ReactNode;
}) {
  return (
    <div className="flex flex-col items-center justify-center gap-2 rounded-lg border border-dashed border-border bg-card/50 px-6 py-10 text-center">
      <Icon className="size-6 text-muted-foreground/60" aria-hidden="true" />
      <div className="text-sm font-medium">{title}</div>
      {description ? <p className="max-w-md text-xs text-muted-foreground">{description}</p> : null}
      {action ? <div className="mt-2">{action}</div> : null}
    </div>
  );
}

export function LoadingBlock({ label = "正在加载…" }: { label?: string }) {
  return (
    <div className="flex items-center justify-center gap-2 rounded-lg border border-border bg-card/60 px-4 py-10 text-xs text-muted-foreground" role="status">
      <Loader2 className="size-4 animate-spin" aria-hidden="true" />
      {label}
    </div>
  );
}

export function JsonBlock({ value, className }: { value: unknown; className?: string }) {
  if (value === undefined || value === null) return <span className="text-xs text-muted-foreground">—</span>;
  let text: string;
  if (typeof value === "string") {
    try {
      text = JSON.stringify(JSON.parse(value), null, 2);
    } catch {
      text = value;
    }
  } else {
    text = JSON.stringify(value, null, 2);
  }
  return (
    <pre className={cn("max-h-80 overflow-auto rounded-md border border-border bg-muted/45 p-3 font-mono text-[11px] leading-relaxed", className)}>
      {text}
    </pre>
  );
}

export function Field({
  label,
  hint,
  htmlFor,
  children,
  className,
}: {
  label?: string;
  hint?: string;
  htmlFor?: string;
  children: ReactNode;
  className?: string;
}) {
  return (
    <div className={cn("flex flex-col gap-1.5", className)}>
      {label ? (
        <label htmlFor={htmlFor} className="text-xs font-medium text-foreground">
          {label}
        </label>
      ) : null}
      {children}
      {hint ? <p className="text-[11px] leading-relaxed text-muted-foreground">{hint}</p> : null}
    </div>
  );
}

export function SectionCard({
  title,
  description,
  actions,
  children,
  className,
}: {
  title: string;
  description?: string;
  actions?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <Card className={cn("overflow-hidden", className)}>
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border px-4 py-3">
        <div>
          <h2 className="text-sm font-semibold">{title}</h2>
          {description ? <p className="mt-0.5 text-xs text-muted-foreground">{description}</p> : null}
        </div>
        {actions ? <div className="flex items-center gap-2">{actions}</div> : null}
      </div>
      <div className="p-4">{children}</div>
    </Card>
  );
}

const statusMap: Record<string, { label: string; variant: BadgeProps["variant"] }> = {
  PUBLISHED: { label: "已发布", variant: "success" },
  DRAFT: { label: "草稿", variant: "secondary" },
  SUCCESS: { label: "成功", variant: "success" },
  RUNNING: { label: "运行中", variant: "info" },
  FAILED: { label: "失败", variant: "destructive" },
  WAITING_APPROVAL: { label: "待审批", variant: "warning" },
  WAITING_CALLBACK: { label: "待回调", variant: "warning" },
  PENDING: { label: "待审批", variant: "warning" },
  APPROVED: { label: "已批准", variant: "success" },
  REJECTED: { label: "已驳回", variant: "destructive" },
  COMPENSATED: { label: "已补偿", variant: "info" },
  RECONCILE: { label: "待核对", variant: "destructive" },
  PROCESSING: { label: "处理中", variant: "info" },
  COMPLETED: { label: "已完成", variant: "success" },
  VERIFIED: { label: "已验证", variant: "success" },
  UNVERIFIED: { label: "未验证", variant: "secondary" },
  safe_write: { label: "低风险写入", variant: "success" },
  guarded_write: { label: "条件审批", variant: "warning" },
  high_risk: { label: "强制审批", variant: "destructive" },
  OK: { label: "成功", variant: "success" },
  ERROR: { label: "失败", variant: "destructive" },
};

export function StatusBadge({ value, className }: { value?: string | null; className?: string }) {
  if (!value) return <span className="text-muted-foreground">—</span>;
  const meta = statusMap[value] ?? { label: value, variant: "outline" as const };
  return (
    <Badge variant={meta.variant} className={className}>
      {meta.label}
    </Badge>
  );
}

export function RoleBadge({ role }: { role: string }) {
  const map: Record<string, string> = { admin: "管理员", operator: "操作员", auditor: "审计员" };
  return <Badge variant="outline">{map[role] ?? role}</Badge>;
}
