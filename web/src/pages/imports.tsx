import { useCallback, useEffect, useState } from "react";
import { FileSpreadsheet, Plus, RefreshCw, Trash2, Upload } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, Field, StatusBadge } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Badge } from "@/components/ui/badge";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import { formatDate, relativeTime } from "@/lib/format";
import type { ImportJobRecord, ImportTemplateRecord } from "@/types";

type ColumnDraft = { name: string; label: string; required: boolean; type: "string" | "number" | "date" };

const typeLabel: Record<string, string> = { string: "文本", number: "数字", date: "日期" };

export function ImportsPage({ onChanged }: { onChanged: () => void }) {
  const [templates, setTemplates] = useState<ImportTemplateRecord[]>([]);
  const [jobs, setJobs] = useState<ImportJobRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [open, setOpen] = useState(false);
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [columns, setColumns] = useState<ColumnDraft[]>([
    { name: "code", label: "编码", required: true, type: "string" },
    { name: "name", label: "名称", required: true, type: "string" },
  ]);
  const [saving, setSaving] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [t, j] = await Promise.all([
        api<ImportTemplateRecord[]>("/api/action/imports/templates"),
        api<ImportJobRecord[]>("/api/action/imports/jobs"),
      ]);
      setTemplates(t);
      setJobs(j);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载导入数据失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  function openCreate() {
    setName("");
    setDescription("");
    setColumns([
      { name: "code", label: "编码", required: true, type: "string" },
      { name: "name", label: "名称", required: true, type: "string" },
    ]);
    setOpen(true);
  }

  function updateColumn(index: number, patch: Partial<ColumnDraft>) {
    setColumns((list) => list.map((c, i) => (i === index ? { ...c, ...patch } : c)));
  }

  async function saveTemplate() {
    if (saving) return;
    if (name.trim().length < 2) {
      toast.error("模板名称需为 2–60 个字符");
      return;
    }
    if (columns.length === 0) {
      toast.error("至少定义一列");
      return;
    }
    if (columns.some((c) => !c.name.trim())) {
      toast.error("所有列都必须填写列名（英文变量名，例如 supplierCode）");
      return;
    }
    const seen = new Set<string>();
    for (const c of columns) {
      const key = c.name.trim().toLowerCase();
      if (seen.has(key)) {
        toast.error(`列名重复：${c.name}`);
        return;
      }
      seen.add(key);
    }
    setSaving(true);
    try {
      await api("/api/action/imports/templates", {
        method: "POST",
        body: {
          name: name.trim(),
          description: description.trim(),
          columns: columns.map((c) => ({ name: c.name.trim(), label: c.label.trim() || c.name.trim(), required: c.required, type: c.type })),
        },
      });
      toast.success("导入模板已创建");
      setOpen(false);
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "创建模板失败");
    } finally {
      setSaving(false);
    }
  }

  const exampleName = templates[0]?.name ?? "供应商主数据";

  return (
    <PageContainer>
      <PageHeader
        title="文件导入"
        description="文件导入统一在对话中通过 MCP 附件完成：模型读取模板、预览校验并等待用户确认后提交。控制台仅管理模板与查看批次记录。"
        actions={
          <>
            <Button variant="outline" size="sm" onClick={() => void load()}>
              <RefreshCw className="size-3.5" /> 刷新记录
            </Button>
            <Button size="sm" onClick={openCreate}>
              <Plus className="size-3.5" /> 新建导入模板
            </Button>
          </>
        }
      />

      <div className="grid gap-4 lg:grid-cols-[1.1fr_1fr]">
        <SectionCard title="在对话中导入文件" description="无需在控制台上传或手动提交；主体授权在「主体与权限」中统一配置。">
          <ol className="space-y-2 text-xs leading-relaxed text-muted-foreground">
            <li className="flex gap-2"><span className="flex size-4 shrink-0 items-center justify-center rounded-full bg-primary/12 text-[10px] font-medium text-primary">1</span><span>在「主体与权限」中为业务主体授予导入模板的预览与提交权限，并为其签发包含 <code className="font-mono">mcp:read</code>（提交还需 <code className="font-mono">mcp:write</code>）的个人密钥。</span></li>
            <li className="flex gap-2"><span className="flex size-4 shrink-0 items-center justify-center rounded-full bg-primary/12 text-[10px] font-medium text-primary">2</span><span>在下方创建导入模板，定义列名、中文标签、是否必填与校验类型（文本 / 数字 / 日期）。</span></li>
            <li className="flex gap-2"><span className="flex size-4 shrink-0 items-center justify-center rounded-full bg-primary/12 text-[10px] font-medium text-primary">3</span><span>在对话中上传 CSV、XLSX 或 XLS 附件（单文件不超过 10 MB，最多 5 万行），要求模型按模板调用 <code className="font-mono">preview_import</code> 检查错误。</span></li>
            <li className="flex gap-2"><span className="flex size-4 shrink-0 items-center justify-center rounded-full bg-primary/12 text-[10px] font-medium text-primary">4</span><span>核对有效行与错误行后明确确认，模型调用 <code className="font-mono">commit_import</code> 仅写入有效行；重复提交返回同一批次。</span></li>
          </ol>
          <div className="mt-4 rounded-md border border-border bg-muted/30 p-3">
            <div className="text-[11px] font-medium text-muted-foreground">示例指令</div>
            <div className="mt-1 font-mono text-xs">请按「{exampleName}」模板预览附件，列出错误行。等我确认后再导入。</div>
          </div>
          <p className="mt-3 text-[11px] leading-relaxed text-muted-foreground">
            文件附件通过客户端工具元数据 <code className="font-mono">openai/fileParams</code> 传递临时下载地址，服务仅允许可信 HTTPS 域名且不跟随跳转。导入完成仅代表本地批次与明细已共同落库，不代表外部业务系统已接收。
          </p>
        </SectionCard>

        <SectionCard title="导入模板" description={`共 ${templates.length} 个模板。模板定义列名、中文标签、必填与校验类型。`}>
          {loading ? (
            <LoadingBlock />
          ) : templates.length === 0 ? (
            <EmptyState icon={FileSpreadsheet} title="还没有模板" description="点击右上角「新建导入模板」创建第一份模板。" />
          ) : (
            <div className="space-y-2">
              {templates.map((t) => (
                <div key={t.id} className="rounded-md border border-border bg-card p-3">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="text-xs font-medium">{t.name}</span>
                    <code className="rounded border border-border bg-muted/40 px-1.5 py-0.5 font-mono text-[10px]">{t.id}</code>
                    <Badge variant="outline">{t.columns.length} 列</Badge>
                  </div>
                  {t.description ? <p className="mt-1 text-[11px] text-muted-foreground">{t.description}</p> : null}
                  <div className="mt-2 flex flex-wrap gap-1">
                    {t.columns.map((c) => (
                      <span key={c.name} className="rounded border border-border bg-muted/35 px-1.5 py-0.5 text-[10px]">
                        {c.name} · {c.label} · {typeLabel[c.type] ?? c.type}{c.required ? " · 必填" : ""}
                      </span>
                    ))}
                  </div>
                  <div className="mt-1.5 text-[10px] text-muted-foreground">创建于 {formatDate(t.createdAt)}</div>
                </div>
              ))}
            </div>
          )}
        </SectionCard>
      </div>

      <SectionCard title="导入批次记录" description={`共 ${jobs.length} 个批次。每次确认导入都会生成可审计批次与逐行数据快照。`}>
        {loading ? (
          <LoadingBlock />
        ) : jobs.length === 0 ? (
          <EmptyState icon={Upload} title="还没有导入批次" description="在对话中确认导入后，刷新即可查看批次和有效行、错误行统计。" />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>批次 ID</TableHead>
                  <TableHead>模板</TableHead>
                  <TableHead>文件</TableHead>
                  <TableHead>业务主体</TableHead>
                  <TableHead>总行数</TableHead>
                  <TableHead>有效</TableHead>
                  <TableHead>错误</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead>导入时间</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {jobs.map((j) => (
                  <TableRow key={j.id}>
                    <TableCell><span className="font-mono text-[10px]">{j.id}</span></TableCell>
                    <TableCell>{j.templateName}</TableCell>
                    <TableCell className="max-w-44 truncate">{j.fileName}</TableCell>
                    <TableCell className="font-mono text-[11px]">{j.subject ?? "—"}</TableCell>
                    <TableCell className="tabular-nums">{j.totalRows}</TableCell>
                    <TableCell className="tabular-nums text-[var(--success)]">{j.validRows}</TableCell>
                    <TableCell className="tabular-nums text-destructive">{j.errorRows}</TableCell>
                    <TableCell><StatusBadge value={j.status} /></TableCell>
                    <TableCell title={formatDate(j.createdAt)}>{relativeTime(j.createdAt)}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </div>
        )}
      </SectionCard>

      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent className="max-w-2xl">
          <DialogHeader>
            <DialogTitle>新建导入模板</DialogTitle>
            <DialogDescription>定义列名（英文变量名）、中文标签、是否必填与校验类型。附件首行需包含所有模板列。</DialogDescription>
          </DialogHeader>
          <div className="max-h-[62vh] space-y-3 overflow-y-auto border-y border-border px-5 py-4">
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="模板名称">
                <Input value={name} onChange={(e) => setName(e.target.value)} placeholder="例如 客户主数据导入" maxLength={60} />
              </Field>
              <Field label="描述（可选）">
                <Textarea rows={1} className="min-h-8" value={description} onChange={(e) => setDescription(e.target.value)} placeholder="用途说明" maxLength={160} />
              </Field>
            </div>
            <div>
              <div className="mb-1.5 text-xs font-semibold">列定义</div>
              <div className="space-y-2">
                {columns.map((c, idx) => (
                  <div key={idx} className="grid gap-2 rounded-md border border-border bg-muted/20 p-2 sm:grid-cols-[1.2fr_1fr_92px_auto_auto] sm:items-center">
                    <Input value={c.name} onChange={(e) => updateColumn(idx, { name: e.target.value })} placeholder="列名（如 taxNo）" aria-label={`第 ${idx + 1} 列列名`} />
                    <Input value={c.label} onChange={(e) => updateColumn(idx, { label: e.target.value })} placeholder="中文标签" aria-label={`第 ${idx + 1} 列中文标签`} />
                    <Select value={c.type} onValueChange={(v) => updateColumn(idx, { type: v as ColumnDraft["type"] })}>
                      <SelectTrigger aria-label={`第 ${idx + 1} 列类型`}><SelectValue /></SelectTrigger>
                      <SelectContent>
                        <SelectItem value="string">文本</SelectItem>
                        <SelectItem value="number">数字</SelectItem>
                        <SelectItem value="date">日期</SelectItem>
                      </SelectContent>
                    </Select>
                    <label className="flex items-center gap-1.5 text-[11px]">
                      <input type="checkbox" className="size-3.5 accent-[var(--primary)]" checked={c.required} onChange={(e) => updateColumn(idx, { required: e.target.checked })} />
                      必填
                    </label>
                    <Button variant="ghost" size="icon-sm" type="button" title="删除列" onClick={() => setColumns((list) => list.filter((_, i) => i !== idx))}>
                      <Trash2 className="size-3.5 text-destructive" />
                    </Button>
                  </div>
                ))}
              </div>
              <Button variant="outline" size="sm" className="mt-2" type="button" onClick={() => setColumns((list) => [...list, { name: "", label: "", required: false, type: "string" }])}>
                <Plus className="size-3.5" /> 添加一列
              </Button>
            </div>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving} onClick={() => void saveTemplate()}>{saving ? "正在保存…" : "保存模板"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}
