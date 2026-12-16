import { useEffect, useState } from "react";
import { Activity, ArrowRight, ClipboardCheck, Database, KeyRound, Layers, ShieldCheck, Workflow } from "lucide-react";
import { PageContainer, PageHeader, StatCard, SectionCard, StatusBadge, LoadingBlock, EmptyState } from "@/components/common";
import { Button } from "@/components/ui/button";
import { api } from "@/lib/api";
import { formatDate, relativeTime } from "@/lib/format";
import type { ApprovalRecord, AuditRecord, Overview } from "@/types";

export function OverviewPage({ overview, onChanged }: { overview: Overview | null; onChanged: () => void }) {
  const [approvals, setApprovals] = useState<ApprovalRecord[]>([]);
  const [audit, setAudit] = useState<AuditRecord[]>([]);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let alive = true;
    void (async () => {
      try {
        const [a, l] = await Promise.all([
          api<ApprovalRecord[]>("/api/action/approvals?status=PENDING"),
          api<AuditRecord[]>("/api/audit?limit=8"),
        ]);
        if (!alive) return;
        setApprovals(a);
        setAudit(l);
      } finally {
        if (alive) setLoading(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [overview]);

  useEffect(() => {
    onChanged();
  }, []);

  const o = overview;
  return (
    <PageContainer>
      <PageHeader
        title="统一工作台"
        description="一个服务、一个 /mcp 入口、一把密钥：统一管理数据查询授权、业务动作审批与文件导入。"
        actions={
          <>
            <Button variant="outline" size="sm" asChild>
              <a href="#/mcp">查看接入指南</a>
            </Button>
            <Button size="sm" asChild>
              <a href="#/flows">管理业务流程</a>
            </Button>
          </>
        }
      />
      <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard label="数据查询" value={o?.datasets ?? 0} hint={`${o?.publishedDatasets ?? 0} 个已发布数据集 · ${o?.metrics ?? 0} 个指标`} icon={Database} tone="info" />
        <StatCard label="业务动作" value={o?.flows ?? 0} hint={`${o?.publishedFlows ?? 0} 条已发布 · ${o?.mcpTools ?? 0} 个 MCP 工具`} icon={Workflow} tone="primary" />
        <StatCard label="待人工审批" value={o?.pendingApprovals ?? 0} hint={`${o?.executions ?? 0} 条执行记录 · ${o?.reconcile ?? 0} 条待核对`} icon={ClipboardCheck} tone={o?.pendingApprovals ? "warning" : "success"} />
        <StatCard label="主体与密钥" value={o?.subjects ?? 0} hint={`${o?.keys ?? 0} 把有效密钥 · ${o?.users ?? 0} 个控制台用户`} icon={ShieldCheck} tone="success" />
      </div>
      <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard label="数据源" value={o?.sources ?? 0} hint={`${o?.principals ?? 0} 个数仓主体 · ${o?.bindings ?? 0} 个绑定`} icon={Layers} />
        <StatCard label="下游连接" value={o?.connections ?? 0} hint="HTTP / SOAP / JDBC / 通知" icon={Workflow} />
        <StatCard label="导入模板" value={o?.importTemplates ?? 0} hint={`${o?.importJobs ?? 0} 个导入批次`} icon={KeyRound} />
        <StatCard label="审计事件" value={audit.length > 0 ? "实时" : "—"} hint="查数、授权、审批、写入与导入统一追踪" icon={Activity} />
      </div>

      <div className="grid gap-4 xl:grid-cols-[1.2fr_1fr]">
        <SectionCard
          title="待审批事项"
          description="高风险流程写入前需人工确认，审批恢复时会重新核对流程版本、密钥权限与来源。"
          actions={
            <Button variant="ghost" size="sm" asChild>
              <a href="#/approvals">
                全部审批 <ArrowRight className="size-3.5" />
              </a>
            </Button>
          }
        >
          {loading ? (
            <LoadingBlock />
          ) : approvals.length === 0 ? (
            <EmptyState icon={ClipboardCheck} title="当前没有待审批事项" description="高风险写操作提交后会显示在这里。" />
          ) : (
            <div className="divide-y divide-border rounded-md border border-border">
              {approvals.slice(0, 5).map((a) => (
                <a key={a.id} href="#/approvals" className="flex items-center gap-3 px-3 py-2.5 transition-colors hover:bg-muted/40">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2 text-xs font-medium">
                      <span className="truncate">{a.flowName}</span>
                      <StatusBadge value={a.riskTier} />
                    </div>
                    <div className="mt-1 truncate text-[11px] text-muted-foreground">
                      {a.requester} · {a.summary || a.toolName}
                    </div>
                  </div>
                  <div className="shrink-0 text-right text-[10px] text-muted-foreground">
                    <div>{relativeTime(a.createdAt)}</div>
                    <div>{a.clientSource}</div>
                  </div>
                </a>
              ))}
            </div>
          )}
        </SectionCard>
        <SectionCard
          title="最近审计"
          description="平台治理操作与数据域查询事件合并展示。"
          actions={
            <Button variant="ghost" size="sm" asChild>
              <a href="#/audit">
                审计日志 <ArrowRight className="size-3.5" />
              </a>
            </Button>
          }
        >
          {loading ? (
            <LoadingBlock />
          ) : audit.length === 0 ? (
            <EmptyState title="暂无审计记录" />
          ) : (
            <div className="divide-y divide-border rounded-md border border-border">
              {audit.slice(0, 6).map((e) => (
                <div key={e.id} className="flex items-center gap-3 px-3 py-2 text-xs">
                  <StatusBadge value={e.outcome} />
                  <div className="min-w-0 flex-1">
                    <div className="truncate font-medium">{e.action}</div>
                    <div className="truncate text-[11px] text-muted-foreground">
                      {e.actor ?? e.subject ?? "system"} {e.target ? `· ${e.target}` : ""}
                    </div>
                  </div>
                  <div className="shrink-0 text-[10px] text-muted-foreground" title={formatDate(e.time)}>
                    {relativeTime(e.time)}
                  </div>
                </div>
              ))}
            </div>
          )}
        </SectionCard>
      </div>

      <SectionCard title="快速开始" description="按最小权限原则完成配置，再到对话客户端中通过 MCP 使用。">
        <div className="grid gap-3 md:grid-cols-3">
          {[
            { step: "01", title: "创建业务主体", description: "主体统一关联数据绑定、动作流程和导入模板权限。", href: "#/subjects", cta: "管理主体" },
            { step: "02", title: "配置数据源与流程", description: "接入外部 PostgreSQL / MySQL / Doris，或编排业务动作。", href: "#/data/sources", cta: "配置数据源" },
            { step: "03", title: "签发个人密钥", description: "选择 mcp:read / sql / write 范围，用于个人访问或 OAuth 授权。", href: "#/keys", cta: "签发密钥" },
          ].map((item) => (
            <div key={item.step} className="rounded-lg border border-border bg-muted/25 p-3.5">
              <div className="font-mono text-[11px] text-primary">{item.step}</div>
              <div className="mt-1 text-sm font-medium">{item.title}</div>
              <p className="mt-1 text-xs leading-relaxed text-muted-foreground">{item.description}</p>
              <a href={item.href} className="mt-2.5 inline-flex items-center gap-1 text-xs font-medium text-primary hover:underline">
                {item.cta} <ArrowRight className="size-3" />
              </a>
            </div>
          ))}
        </div>
      </SectionCard>
    </PageContainer>
  );
}
