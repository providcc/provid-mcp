import { useCallback, useEffect, useMemo, useState } from "react";
import { Pencil, Plus, RefreshCw, ShieldCheck, Trash2 } from "lucide-react";
import { toast } from "sonner";
import { PageContainer, PageHeader, SectionCard, LoadingBlock, EmptyState, Field, StatusBadge } from "@/components/common";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Switch } from "@/components/ui/switch";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { api } from "@/lib/api";
import { formatDate } from "@/lib/format";
import type { FlowRecord, ImportTemplateRecord, Subject } from "@/types";

type FlowGrant = { flowId: string; preview: boolean; execute: boolean };
type TemplateGrant = { templateId: string; preview: boolean; commit: boolean };

function emptyFlowGrants(flows: FlowRecord[], current: Subject["flows"]): FlowGrant[] {
  const map = new Map(current.map((g) => [g.flowId, g]));
  return flows.map((f) => map.get(f.id) ?? { flowId: f.id, preview: false, execute: false });
}

function emptyTemplateGrants(templates: ImportTemplateRecord[], current: Subject["templates"]): TemplateGrant[] {
  const map = new Map(current.map((g) => [g.templateId, g]));
  return templates.map((t) => map.get(t.id) ?? { templateId: t.id, preview: false, commit: false });
}

export function SubjectsPage({ onChanged }: { onChanged: () => void }) {
  const [subjects, setSubjects] = useState<Subject[]>([]);
  const [flows, setFlows] = useState<FlowRecord[]>([]);
  const [templates, setTemplates] = useState<ImportTemplateRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [editing, setEditing] = useState<Subject | null>(null);
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [enabled, setEnabled] = useState(true);
  const [flowGrants, setFlowGrants] = useState<FlowGrant[]>([]);
  const [templateGrants, setTemplateGrants] = useState<TemplateGrant[]>([]);
  const [saving, setSaving] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [s, f, t] = await Promise.all([
        api<Subject[]>("/api/subjects"),
        api<FlowRecord[]>("/api/action/flows"),
        api<ImportTemplateRecord[]>("/api/action/imports/templates"),
      ]);
      setSubjects(s);
      setFlows(f);
      setTemplates(t);
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "加载主体失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  function openCreate() {
    setEditing(null);
    setName("");
    setDescription("");
    setEnabled(true);
    setFlowGrants(flows.map((f) => ({ flowId: f.id, preview: false, execute: false })));
    setTemplateGrants(templates.map((t) => ({ templateId: t.id, preview: false, commit: false })));
    setDialogOpen(true);
  }

  function openEdit(subject: Subject) {
    setEditing(subject);
    setName(subject.name);
    setDescription(subject.description);
    setEnabled(subject.enabled);
    setFlowGrants(emptyFlowGrants(flows, subject.flows));
    setTemplateGrants(emptyTemplateGrants(templates, subject.templates));
    setDialogOpen(true);
  }

  async function save() {
    if (saving) return;
    if (!editing && !/^[A-Za-z_][A-Za-z0-9_.-]{0,62}$/.test(name.trim())) {
      toast.error("主体名称需以字母或下划线开头，仅含字母、数字、点、横线和下划线");
      return;
    }
    setSaving(true);
    try {
      const selectedFlows = flowGrants.filter((g) => g.preview || g.execute);
      const selectedTemplates = templateGrants.filter((g) => g.preview || g.commit);
      if (editing) {
        await api(`/api/subjects/${encodeURIComponent(editing.name)}`, {
          method: "PUT",
          body: { description: description.trim(), enabled, flows: selectedFlows, templates: selectedTemplates },
        });
        toast.success("主体权限已更新");
      } else {
        await api("/api/subjects", { method: "POST", body: { name: name.trim(), description: description.trim() } });
        if (selectedFlows.length || selectedTemplates.length) {
          await api(`/api/subjects/${encodeURIComponent(name.trim())}`, {
            method: "PUT",
            body: { enabled: true, flows: selectedFlows, templates: selectedTemplates },
          });
        }
        toast.success("业务主体已创建");
      }
      setDialogOpen(false);
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "保存失败");
    } finally {
      setSaving(false);
    }
  }

  async function disable(subject: Subject) {
    if (!window.confirm(`确认停用业务主体「${subject.name}」？其关联密钥将无法继续调用 MCP。`)) return;
    try {
      await api(`/api/subjects/${encodeURIComponent(subject.name)}`, { method: "DELETE" });
      toast.success("主体已停用");
      await load();
      onChanged();
    } catch (err) {
      toast.error(err instanceof Error ? err.message : "停用失败");
    }
  }

  const flowName = useMemo(() => new Map(flows.map((f) => [f.id, f.name])), [flows]);
  const templateName = useMemo(() => new Map(templates.map((t) => [t.id, t.name])), [templates]);

  return (
    <PageContainer>
      <PageHeader
        title="主体与权限"
        description="业务主体统一承载数据绑定、动作流程权限和导入模板权限；MCP 调用按主体、密钥与 OAuth 范围取交集。"
        actions={
          <>
            <Button variant="outline" size="sm" onClick={() => void load()}>
              <RefreshCw className="size-3.5" /> 刷新
            </Button>
            <Button size="sm" onClick={openCreate}>
              <Plus className="size-3.5" /> 新建主体
            </Button>
          </>
        }
      />
      <SectionCard title="业务主体" description={`共 ${subjects.length} 个主体。数据绑定在「访问策略」中配置。`}>
        {loading ? (
          <LoadingBlock />
        ) : subjects.length === 0 ? (
          <EmptyState icon={ShieldCheck} title="还没有业务主体" description="创建主体后，再为其签发个人密钥并配置数据与动作权限。" action={<Button size="sm" onClick={openCreate}><Plus className="size-3.5" />新建主体</Button>} />
        ) : (
          <div className="overflow-hidden rounded-md border border-border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>主体</TableHead>
                  <TableHead>数据绑定</TableHead>
                  <TableHead>动作流程权限</TableHead>
                  <TableHead>导入模板权限</TableHead>
                  <TableHead>状态</TableHead>
                  <TableHead className="text-right">操作</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {subjects.map((s) => (
                  <TableRow key={s.name}>
                    <TableCell>
                      <div className="font-mono text-xs font-medium">{s.name}</div>
                      <div className="mt-0.5 max-w-48 truncate text-[11px] text-muted-foreground">{s.description || "—"}</div>
                      <div className="mt-0.5 text-[10px] text-muted-foreground">更新于 {formatDate(s.updatedAt)}</div>
                    </TableCell>
                    <TableCell>
                      {Object.keys(s.dataBindings).length === 0 ? (
                        <span className="text-muted-foreground">未绑定</span>
                      ) : (
                        <div className="flex flex-wrap gap-1">
                          {Object.entries(s.dataBindings).map(([service, principal]) => (
                            <span key={service} className="rounded border border-border bg-muted/40 px-1.5 py-0.5 font-mono text-[10px]">{service} · {principal}</span>
                          ))}
                        </div>
                      )}
                    </TableCell>
                    <TableCell>
                      {s.flows.length === 0 ? (
                        <span className="text-muted-foreground">未授权</span>
                      ) : (
                        <div className="space-y-1">
                          {s.flows.map((g) => (
                            <div key={g.flowId} className="flex flex-wrap items-center gap-1 text-[11px]">
                              <span>{flowName.get(g.flowId) ?? g.flowId}</span>
                              {g.preview ? <BadgeLike>预演</BadgeLike> : null}
                              {g.execute ? <BadgeLike>执行</BadgeLike> : null}
                            </div>
                          ))}
                        </div>
                      )}
                    </TableCell>
                    <TableCell>
                      {s.templates.length === 0 ? (
                        <span className="text-muted-foreground">未授权</span>
                      ) : (
                        <div className="space-y-1">
                          {s.templates.map((g) => (
                            <div key={g.templateId} className="flex flex-wrap items-center gap-1 text-[11px]">
                              <span>{templateName.get(g.templateId) ?? g.templateId}</span>
                              {g.preview ? <BadgeLike>预览</BadgeLike> : null}
                              {g.commit ? <BadgeLike>提交</BadgeLike> : null}
                            </div>
                          ))}
                        </div>
                      )}
                    </TableCell>
                    <TableCell>{s.enabled ? <StatusBadge value="PUBLISHED" /> : <StatusBadge value="REJECTED" />}</TableCell>
                    <TableCell>
                      <div className="flex justify-end gap-1">
                        <Button variant="ghost" size="icon-sm" title="编辑权限" onClick={() => openEdit(s)}>
                          <Pencil className="size-3.5" />
                        </Button>
                        <Button variant="ghost" size="icon-sm" title="停用主体" disabled={!s.enabled} onClick={() => void disable(s)}>
                          <Trash2 className="size-3.5 text-destructive" />
                        </Button>
                      </div>
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </div>
        )}
      </SectionCard>

      <Dialog open={dialogOpen} onOpenChange={setDialogOpen}>
        <DialogContent className="max-w-2xl">
          <DialogHeader>
            <DialogTitle>{editing ? `编辑主体 · ${editing.name}` : "新建业务主体"}</DialogTitle>
            <DialogDescription>主体权限与密钥范围取交集；未选中的流程或模板不会被该主体调用。</DialogDescription>
          </DialogHeader>
          <div className="max-h-[62vh] space-y-4 overflow-y-auto border-y border-border px-5 py-4">
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="主体名称" hint={editing ? "主体名称创建后不可修改。" : "字母或下划线开头，可含数字、点、横线和下划线。"}>
                <Input value={name} disabled={!!editing} onChange={(e) => setName(e.target.value)} placeholder="例如 sales-east-ops" />
              </Field>
              <Field label="描述">
                <Input value={description} onChange={(e) => setDescription(e.target.value)} placeholder="用途说明（可选）" />
              </Field>
            </div>
            {editing ? (
              <div className="flex items-center justify-between rounded-md border border-border bg-muted/30 px-3 py-2">
                <div>
                  <div className="text-xs font-medium">启用主体</div>
                  <div className="text-[11px] text-muted-foreground">停用后关联密钥与 OAuth 授权立即无法访问 MCP。</div>
                </div>
                <Switch checked={enabled} onCheckedChange={setEnabled} aria-label="启用主体" />
              </div>
            ) : null}

            <div>
              <div className="mb-2 text-xs font-semibold">业务动作授权</div>
              {flows.length === 0 ? (
                <p className="text-xs text-muted-foreground">暂无可授权流程，请先在「流程管理」中创建。</p>
              ) : (
                <div className="overflow-hidden rounded-md border border-border">
                  <table className="w-full text-xs">
                    <thead className="border-b border-border bg-muted/35 text-[11px] text-muted-foreground">
                      <tr>
                        <th className="px-3 py-2 text-left font-medium">流程</th>
                        <th className="px-3 py-2 text-center font-medium">预演</th>
                        <th className="px-3 py-2 text-center font-medium">正式执行</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-border/70">
                      {flows.map((f, idx) => {
                        const grant = flowGrants.find((g) => g.flowId === f.id) ?? { flowId: f.id, preview: false, execute: false };
                        return (
                          <tr key={f.id}>
                            <td className="px-3 py-2">
                              <div className="font-medium">{f.name}</div>
                              <div className="font-mono text-[10px] text-muted-foreground">{f.toolName} · {f.status === "PUBLISHED" ? "已发布" : "草稿"}</div>
                            </td>
                            <td className="px-3 py-2 text-center">
                              <Switch checked={grant.preview} onCheckedChange={(v) => setFlowGrants((list) => {
                                const next = [...list];
                                const i = next.findIndex((g) => g.flowId === f.id);
                                const item = { ...(i >= 0 ? next[i] : { flowId: f.id, preview: false, execute: false }), preview: v };
                                if (i >= 0) next[i] = item; else next.push(item);
                                return next;
                              })} aria-label={`${f.name} 预演`} />
                            </td>
                            <td className="px-3 py-2 text-center">
                              <Switch checked={grant.execute} onCheckedChange={(v) => setFlowGrants((list) => {
                                const next = [...list];
                                const i = next.findIndex((g) => g.flowId === f.id);
                                const item = { ...(i >= 0 ? next[i] : { flowId: f.id, preview: false, execute: false }), execute: v };
                                if (i >= 0) next[i] = item; else next.push(item);
                                return next;
                              })} aria-label={`${f.name} 正式执行`} />
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              )}
              <p className="mt-1.5 text-[11px] text-muted-foreground">正式执行还需要密钥或 OAuth 授权包含 <code className="font-mono">mcp:write</code>。</p>
            </div>

            <div>
              <div className="mb-2 text-xs font-semibold">文件导入模板授权</div>
              {templates.length === 0 ? (
                <p className="text-xs text-muted-foreground">暂无导入模板，请先在「文件导入」中创建。</p>
              ) : (
                <div className="overflow-hidden rounded-md border border-border">
                  <table className="w-full text-xs">
                    <thead className="border-b border-border bg-muted/35 text-[11px] text-muted-foreground">
                      <tr>
                        <th className="px-3 py-2 text-left font-medium">模板</th>
                        <th className="px-3 py-2 text-center font-medium">附件预览</th>
                        <th className="px-3 py-2 text-center font-medium">确认提交</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-border/70">
                      {templates.map((t) => {
                        const grant = templateGrants.find((g) => g.templateId === t.id) ?? { templateId: t.id, preview: false, commit: false };
                        return (
                          <tr key={t.id}>
                            <td className="px-3 py-2">
                              <div className="font-medium">{t.name}</div>
                              <div className="font-mono text-[10px] text-muted-foreground">{t.id} · {t.columns.length} 列</div>
                            </td>
                            <td className="px-3 py-2 text-center">
                              <Switch checked={grant.preview} onCheckedChange={(v) => setTemplateGrants((list) => {
                                const next = [...list];
                                const i = next.findIndex((g) => g.templateId === t.id);
                                const item = { ...(i >= 0 ? next[i] : { templateId: t.id, preview: false, commit: false }), preview: v };
                                if (i >= 0) next[i] = item; else next.push(item);
                                return next;
                              })} aria-label={`${t.name} 预览`} />
                            </td>
                            <td className="px-3 py-2 text-center">
                              <Switch checked={grant.commit} onCheckedChange={(v) => setTemplateGrants((list) => {
                                const next = [...list];
                                const i = next.findIndex((g) => g.templateId === t.id);
                                const item = { ...(i >= 0 ? next[i] : { templateId: t.id, preview: false, commit: false }), commit: v };
                                if (i >= 0) next[i] = item; else next.push(item);
                                return next;
                              })} aria-label={`${t.name} 提交`} />
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              )}
            </div>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setDialogOpen(false)}>取消</Button>
            <Button size="sm" disabled={saving} onClick={() => void save()}>{saving ? "正在保存…" : editing ? "保存变更" : "创建主体"}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </PageContainer>
  );
}

function BadgeLike({ children }: { children: import("react").ReactNode }) {
  return <span className="rounded border border-border bg-muted/50 px-1 py-0.5 text-[10px] text-muted-foreground">{children}</span>;
}
