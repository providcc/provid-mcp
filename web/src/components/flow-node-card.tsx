import { Handle, Position, type NodeProps } from "@xyflow/react";
import {
  Bell,
  Braces,
  Bug,
  Cable,
  CheckCheck,
  Clock3,
  CloudDownload,
  CloudUpload,
  Code2,
  Database,
  Download,
  FileCode2,
  FileText,
  Filter,
  GitBranch,
  Globe,
  HardDrive,
  ListOrdered,
  Mail,
  Merge,
  Network,
  Package,
  Play,
  PlayCircle,
  Plug,
  Scissors,
  Search,
  Send,
  ShieldCheck,
  Shuffle,
  Sparkles,
  Split,
  StickyNote,
  Terminal,
  Timer,
  Undo2,
  Upload,
  UserCheck,
  Variable,
  Waypoints,
  Webhook,
  Workflow,
  type LucideIcon,
} from "lucide-react";
import type { FlowNodeData } from "@/lib/flow-layout";

const ICON_BY_NAME: Record<string, LucideIcon> = {
  plug: Plug,
  webhook: Webhook,
  clock: Clock3,
  globe: Globe,
  "file-code": FileCode2,
  bell: Bell,
  mail: Mail,
  database: Database,
  "hard-drive": HardDrive,
  braces: Braces,
  search: Search,
  cable: Cable,
  download: Download,
  upload: Upload,
  "cloud-download": CloudDownload,
  "cloud-upload": CloudUpload,
  send: Send,
  network: Network,
  waypoints: Waypoints,
  shuffle: Shuffle,
  filter: Filter,
  sparkles: Sparkles,
  "file-text": FileText,
  scissors: Scissors,
  package: Package,
  merge: Merge,
  split: Split,
  variable: Variable,
  "check-check": CheckCheck,
  code: Code2,
  "sticky-note": StickyNote,
  bug: Bug,
  terminal: Terminal,
  "git-branch": GitBranch,
  "user-check": UserCheck,
  "list-ordered": ListOrdered,
  "play-circle": PlayCircle,
  timer: Timer,
  workflow: Workflow,
  undo: Undo2,
};

const KIND_ICON: Record<string, LucideIcon> = {
  mcp_action: Plug,
  webhook: Webhook,
  schedule: Clock3,
  http: Globe,
  soap: FileCode2,
  postgres: Database,
  mysql: Database,
  doris: Database,
  im_bot: Bell,
  mapping: Waypoints,
  xml_json: Braces,
  schema_validate: ShieldCheck,
  script: Code2,
  switch: GitBranch,
  approval: UserCheck,
  compensate: Undo2,
};

const CATEGORY_COLOR: Record<string, string> = {
  trigger: "bg-primary/10 text-primary",
  connector: "bg-[var(--info-soft)] text-[var(--info)]",
  transform: "bg-[var(--warning-soft)] text-[var(--warning)]",
  control: "bg-[color-mix(in_oklab,oklch(0.58_0.2_12)_12%,transparent)] text-[oklch(0.58_0.2_12)]",
  reliability: "bg-[color-mix(in_oklab,oklch(0.62_0.17_55)_14%,transparent)] text-[oklch(0.55_0.17_55)]",
};

const KIND_LABEL: Record<string, string> = {
  mcp_action: "MCP 入口",
  webhook: "MCP 入口",
  schedule: "定时调度",
  http: "HTTP 接口",
  soap: "SOAP 接口",
  postgres: "PostgreSQL",
  mysql: "MySQL",
  doris: "Doris",
  im_bot: "消息通知",
  mapping: "字段映射",
  xml_json: "XML ↔ JSON",
  schema_validate: "结构校验",
  script: "表达式",
  switch: "条件路由",
  approval: "人工审批",
  compensate: "失败补偿",
};

export function nodeIcon(icon?: string, kind?: string): LucideIcon {
  return ICON_BY_NAME[icon ?? ""] ?? KIND_ICON[kind ?? ""] ?? Braces;
}

export function FlowNodeCard({ data, selected, isConnectable }: NodeProps) {
  const d = data as FlowNodeData;
  const terminal = d.end || d.category === "trigger";
  const Icon = nodeIcon(d.icon, d.kind);
  const statusClass =
    d.status === "success" ? "border-[var(--success)]/60"
      : d.status === "failed" ? "border-destructive/60"
        : d.status === "running" ? "border-[var(--info)]/60"
          : "";
  return (
    <div
      className={`relative flex items-center border bg-card text-card-foreground shadow-sm transition-shadow ${terminal ? "h-[34px] w-[76px] justify-center gap-1 rounded-full border-primary/30" : "h-[62px] w-[160px] gap-2 rounded-md px-2"} ${selected ? "border-primary ring-2 ring-primary/25" : "border-border"} ${statusClass}`}
    >
      {isConnectable ? (
        <>
          <Handle type="target" position={Position.Left} id="left" className="!size-1.5 !border-0 !bg-muted-foreground/50 !opacity-60" />
          <Handle type="source" position={Position.Right} id="right" className="!size-1.5 !border-0 !bg-muted-foreground/50 !opacity-60" />
          <Handle type="target" position={Position.Top} id="top" className="!size-1.5 !border-0 !bg-muted-foreground/50 !opacity-0" />
          <Handle type="target" position={Position.Bottom} id="bottom" className="!size-1.5 !border-0 !bg-muted-foreground/50 !opacity-0" />
          <Handle type="source" position={Position.Top} id="up" className="!size-1.5 !border-0 !bg-muted-foreground/50 !opacity-0" />
          <Handle type="source" position={Position.Bottom} id="down" className="!size-1.5 !border-0 !bg-muted-foreground/50 !opacity-0" />
        </>
      ) : null}
      {terminal ? (
        <>
          <Icon className="size-3 text-primary" aria-hidden="true" />
          <span className="text-[11px] font-medium text-primary">{d.end ? "结束" : "开始"}</span>
        </>
      ) : (
        <>
          <span className={`flex size-6 shrink-0 items-center justify-center rounded ${CATEGORY_COLOR[d.category] ?? "bg-muted text-muted-foreground"}`}>
            <Icon className="size-3.5" aria-hidden="true" />
          </span>
          <div className="min-w-0 flex-1">
            <div className="truncate text-[12px] font-medium leading-[1.25]" title={d.label}>{d.label}</div>
            <div className="mt-0.5 flex items-center gap-1 truncate text-[10px] leading-[1.2] text-muted-foreground" title={d.kind}>
              <span className="truncate">{d.kindLabel ?? KIND_LABEL[d.kind] ?? d.kind}</span>
              {d.status && d.status !== "idle" ? (
                <span className={`size-1.5 shrink-0 rounded-full ${d.status === "success" ? "bg-[var(--success)]" : d.status === "failed" ? "bg-destructive" : "bg-[var(--info)]"}`} />
              ) : null}
            </div>
          </div>
        </>
      )}
    </div>
  );
}

export const studioNodeTypes = { flowNode: FlowNodeCard };
