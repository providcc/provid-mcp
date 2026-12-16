import { useEffect, useMemo, useState } from "react";
import { Check, Copy, KeyRound, Plug, ShieldCheck } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Badge } from "@/components/ui/badge";
import { api } from "@/lib/api";
import type { McpMeta } from "@/types";

const scopeLabels: Record<string, string> = {
  "mcp:read": "读取与预演",
  "mcp:sql": "明细 SQL 查询",
  "mcp:write": "正式写入与提交导入",
};

function CopyLine({ label, value }: { label: string; value: string }) {
  const [copied, setCopied] = useState(false);
  async function copy() {
    try {
      await navigator.clipboard.writeText(value);
      setCopied(true);
      toast.success("已复制到剪贴板");
      window.setTimeout(() => setCopied(false), 1800);
    } catch {
      toast.error("复制失败，请手动选择文本复制");
    }
  }
  return (
    <div className="rounded-md border border-border bg-muted/35 p-3">
      <div className="mb-1.5 flex items-center justify-between gap-2">
        <span className="text-[11px] font-medium text-muted-foreground">{label}</span>
        <Button variant="ghost" size="icon-sm" onClick={() => void copy()} aria-label={`复制${label}`} title="复制">
          {copied ? <Check className="size-3.5 text-primary" /> : <Copy className="size-3.5" />}
        </Button>
      </div>
      <code className="block break-all font-mono text-xs text-foreground">{value}</code>
    </div>
  );
}

export function McpGuidePage() {
  const [meta, setMeta] = useState<McpMeta | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    void api<McpMeta>("/api/mcp/meta")
      .then(setMeta)
      .finally(() => setLoading(false));
  }, []);

  const grouped = useMemo(() => {
    if (!meta) return [];
    const groups: Record<string, typeof meta.tools> = {};
    for (const t of meta.tools) (groups[t.domain] ??= []).push(t);
    return [
      { domain: "data", title: "数据查询工具（7）", items: groups.data ?? [] },
      { domain: "action", title: "业务动作工具（5）", items: groups.action ?? [] },
      { domain: "import", title: "文件导入工具（4）", items: groups.import ?? [] },
    ];
  }, [meta]);

  if (loading) return <PageContainer><LoadingBlock /></PageContainer>;
  if (!meta) return <PageContainer><EmptyState title="无法加载接入信息" description="请确认后端服务正常运行。" /></PageContainer>;

  return (
    <PageContainer>
      <PageHeader
        title="MCP 接入指南"
        description="对外仅保留一个 /mcp Streamable HTTP 入口，支持 OAuth 2.0 与个人访问密钥。文件导入在对话附件中完成。"
        actions={
          <Button size="sm" asChild>
            <a href="#/keys">
              <KeyRound className="size-3.5" /> 签发个人密钥
            </a>
          </Button>
        }
      />
      <div className="grid gap-4 xl:grid-cols-[1.1fr_1fr]">
        <SectionCard title="服务端点" description="客户端使用同一服务地址完成工具发现与业务调用。">
          <div className="space-y-2.5">
            <CopyLine label="MCP 地址（Streamable HTTP）" value={meta.mcpUrl} />
            <CopyLine label="OAuth 客户端 ID" value={meta.clientId} />
            <CopyLine label="OAuth 回调地址" value={meta.redirectUri || "待配置（设置 PROVID_MCP_REDIRECT）"} />
            <CopyLine label="受保护资源元数据" value={meta.protectedResourceMetadata} />
            <div className="flex flex-wrap items-center gap-2 text-xs">
              <Badge variant={meta.oauthEnabled ? "success" : "warning"}>{meta.oauthEnabled ? "OAuth 授权码已启用" : "OAuth 待配置"}</Badge>
              <Badge variant="outline">版本 {meta.version}</Badge>
              <Badge variant="outline">{meta.transport}</Badge>
            </div>
          </div>
        </SectionCard>
        <SectionCard title="认证与权限范围" description="主体策略、密钥范围与 OAuth 授权三者取交集，遵循最小权限原则。">
          <div className="space-y-2">
            {meta.scopes.map((scope) => (
              <div key={scope} className="flex items-start gap-2 rounded-md border border-border bg-muted/25 px-3 py-2">
                <ShieldCheck className="mt-0.5 size-3.5 shrink-0 text-primary" />
                <div>
                  <code className="font-mono text-xs font-medium">{scope}</code>
                  <div className="text-[11px] text-muted-foreground">{scopeLabels[scope] ?? scope}</div>
                </div>
              </div>
            ))}
            <p className="text-[11px] leading-relaxed text-muted-foreground">
              客户端先向 <code className="font-mono">{meta.authorizationEndpoint}</code> 发起授权码 + PKCE S256 流程，再向{" "}
              <code className="font-mono">{meta.tokenEndpoint}</code> 换取访问令牌。访问令牌 15 分钟有效，刷新令牌 30 天且每次轮换；复用旧刷新令牌会撤销整组授权。
            </p>
            <p className="text-[11px] leading-relaxed text-muted-foreground">
              也可以直接使用个人访问密钥（<code className="font-mono">Authorization: Bearer pmk_live_...</code>）连接。个人密钥不会自动获得新增流程或模板权限。
            </p>
          </div>
        </SectionCard>
      </div>

      <SectionCard title="工具目录" description={`共 ${meta.tools.length} 个工具：7 个数据查询、5 个业务动作、4 个文件导入。`}>
        <div className="space-y-4">
          {grouped.map((group) => (
            <div key={group.domain}>
              <div className="mb-2 flex items-center gap-2">
                <Plug className="size-3.5 text-primary" />
                <h3 className="text-xs font-semibold">{group.title}</h3>
              </div>
              <div className="overflow-hidden rounded-md border border-border">
                <table className="w-full text-xs">
                  <thead className="border-b border-border bg-muted/35 text-left text-[11px] text-muted-foreground">
                    <tr>
                      <th className="px-3 py-2 font-medium">工具名</th>
                      <th className="px-3 py-2 font-medium">说明</th>
                      <th className="hidden px-3 py-2 font-medium sm:table-cell">最低 Scope</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-border/70">
                    {group.items.map((tool) => (
                      <tr key={tool.name} className="hover:bg-muted/25">
                        <td className="whitespace-nowrap px-3 py-2 font-mono text-[11px] font-medium">{tool.name}</td>
                        <td className="px-3 py-2 text-muted-foreground">{tool.description}</td>
                        <td className="hidden whitespace-nowrap px-3 py-2 sm:table-cell">
                          <div className="flex flex-wrap gap-1">
                            {tool.scopes.map((s) => (
                              <Badge key={s} variant="outline" className="font-mono text-[10px]">
                                {s}
                              </Badge>
                            ))}
                          </div>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          ))}
        </div>
      </SectionCard>

      <SectionCard title="文件导入示例" description="在支持附件传递的对话客户端中上传 CSV / XLSX / XLS，并通过工具元数据自动填充临时下载地址。">
        <ol className="list-decimal space-y-1.5 pl-5 text-xs leading-relaxed text-muted-foreground">
          <li>在「主体与权限」中为业务主体授予导入模板的预览与提交权限。</li>
          <li>在「文件导入」创建模板，定义列名、中文标签、必填和类型（文本 / 数字 / 日期）。</li>
          <li>在对话中附加表格文件，要求模型按模板预览；确认有效行和错误行后，再明确回复确认提交。</li>
          <li>提交结果会生成本地导入批次与逐行快照，可要求模型通过 <code className="font-mono">get_import_status</code> 查询回执。</li>
        </ol>
      </SectionCard>
    </PageContainer>
  );
}
