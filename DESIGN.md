# Provid MCP 架构与工程设计

**版本 0.1.0 · 2026-12** · Apache-2.0

## 1. 目标与边界

Provid MCP 将企业数据读取与受控业务动作统一到一个可自托管的 MCP 网关中：

- 一个业务主体同时拥有数据范围、动作流程权限与导入模板权限；
- 一次 OAuth 授权或个人访问密钥调用全部 16 个 MCP 工具；
- 查询、预演、审批、写入、导入与治理操作共用统一审计；
- 项目自身状态只依赖本地 SQLite，外部数据源与下游目标独立连接；
- 控制台中文优先，使用 shadcn/ui 统一交互与明暗主题。

首版部署假设为单进程、单实例、单个持久化卷。跨系统恰好一次、多副本一致性、并行流程恢复不在承诺范围内。

## 2. 模块与工程布局

```text
provid-mcp/
├── server/src/main/java/cc/provid/mcp/
│   ├── App.java                 # Spring Boot 启动与统一主密钥/状态库 Bean
│   ├── platform/                # SQLite DDL、认证会话、主体、密钥、OAuth 数据表、Caller、审计、安全过滤
│   ├── data/                    # 数据源方言 SPI、目录发布、指标/明细查询、血缘、通讯录同步
│   ├── action/                  # 连接、Flow DSL/引擎、审批、幂等执行、SQL 绑定、附件导入
│   └── api/                     # 平台 REST、数据域管理接口、动作域管理接口、MCP 16 工具与 OAuth 控制器
├── server/src/main/resources/   # application.yml、seed.json（演示草稿）、JDBC 方言 SPI 注册
├── web/                         # React 19 + Vite + Tailwind v4 + shadcn/ui + @xyflow/react
├── deploy/                      # Dockerfile、Dockerfile.runtime、compose.yaml、build.sh、notices.py
└── docs/                        # 验收记录
```

依赖方向：`platform` 不依赖 `data`/`action`；`api` 编排平台、数据与动作服务；`action.SourceVerifier` 调用 `data.Queries` 完成进程内来源核验；前端只通过 REST 与 `/mcp` 交互。

## 3. 统一状态库与加密

### 3.1 SQLite 单库

`spring.datasource.url` 默认 `jdbc:sqlite:data/provid-mcp.db`。Spring JDBC/HikariCP 为平台与动作表提供事务；数据域 `SqliteStore` 使用同一路径的直接 JDBC 连接维护 `state`、`releases`、`grants`、`lineage` 等表。两者共用 SQLite WAL、`busy_timeout=10000`，应用内写操作串行化在短事务内完成，外部网络调用永不包裹在本地事务内。

主要表：

- **平台**：`users`、`sessions`、`subjects`、`subject_action_grants`、`subject_import_grants`、`api_keys`、`oauth_grants`、`audit_logs`、`query_receipts`。
- **数据域**：`state`（加密控制快照：数据源、数仓主体、绑定、目录同步状态）、`releases`、`release_upstreams`、`release_metrics`、`catalog_fts`、`grant_entries`、`lineage_nodes`、`lineage_edges`、`audit`。
- **动作域**：`connections`、`flows`、`published_versions`、`executions`、`execution_guard`、`effect_log`、`idempotency_keys`、`approvals`、`import_templates`、`import_jobs`、`import_rows`、`import_owners`、`import_claims`。

启动恢复护栏：中断的 `RUNNING` 执行与 `PROCESSING` 审批标记为 `RECONCILE`，不自动重发外部副作用；缺少发布版本的已发布流程退回 `DRAFT`。

### 3.2 主密钥与信封

所有加密共享同一 `PROVID_MCP_MASTER_KEY`（至少 32 字符），通过 SHA-256 派生 256 位 AES 密钥，不设默认值：

- **字段加密** `Crypto`：`v1:<base64(12B nonce + ciphertext + tag)>`，AES-256-GCM，强制 AAD；下游连接凭据使用 `"connection:" + id` 作为 AAD，防止行间密文替换。
- **状态信封** `Secrets`：版本字节 `1` + 12B nonce + 密文 + tag，附加认证数据 `{1}`；用于数据域控制快照与审计事件。`Secrets` 同时提供随机令牌与 SHA-256 摘要静态方法。

### 3.3 统一数据域与平台协同

平台 `subjects` 创建/启停时同步写入数据域 `state.users` 镜像，使数据域绑定、通讯录暂停和 `DataActors` 身份校验保持一致。`TokenService` 解析 MCP 凭据时会在 `subjects` 与数据域镜像上共同确认主体仍启用。数据域 `Access.resolve` 已改为信任统一身份并检查用户启用状态、版本与目录可用性，不再依赖旧数据域令牌。

## 4. 统一身份、主体与调用者

### 4.1 控制台账号与业务主体

- `users` 是控制台登录账号，支持 `ADMIN` / `OPERATOR` / `AUDITOR`，密码 BCrypt-12；登录生成随机令牌，数据库只存摘要，`pm_session` Cookie 为 HttpOnly + SameSite=Lax。
- `subjects` 是业务主体，统一承载：
  - 数据域绑定（`subject/service -> principal` 与数据集、字段、行级区域）；
  - 动作流程授权（`can_preview` / `can_execute`）；
  - 导入模板授权（`can_preview` / `can_commit`）。
- `api_keys` 绑定主体，带 `scopes`（`mcp:read`、`mcp:sql`、`mcp:write`）、可选有效期与吊销标记；原文格式 `pmk_live_...`，仅存 SHA-256 摘要。
- `oauth_grants` 保存授权码、访问令牌、刷新令牌摘要及 family/scope/PKCE challenge/client/redirect/resource/expires。刷新令牌轮换后复用旧值会删除整组 family；吊销个人密钥同步清除相关 OAuth 授权。

### 4.2 `Caller` 交集模型

`TokenService` 将个人密钥或 OAuth 访问令牌解析为不可变 `Caller`：

```
有效权限 = 主体授权 ∩ 密钥 scope ∩ OAuth grant scope
```

`Caller` 预先计算该主体在每个流程上的有效权限集合（`discover` / `preview` / `execute` / `status`）与每个导入模板权限（`preview` / `commit`）。`Can(flow, execute)` 与 `canImport(template, commit)` 同时检查 `mcp:write`；其余读取/预演检查 `mcp:read`。审批恢复时 `FlowService.recheck` 通过 `TokenService.caller(keyId)` 重新解析原密钥/原 OAuth family 的有效权限，确保撤权、吊销与范围收窄立即生效。

数据域调用由 `DataActors.caller(subject, sql)` 生成统一 `Auth.Identity`（`sql` 来自调用方是否拥有 `mcp:sql`），源回执重放时按原主体与当前数据域用户状态重建身份。

### 4.3 OAuth 2.0

预注册单客户端模型：

- 元数据：`/.well-known/oauth-protected-resource/mcp` 与 `/.well-known/oauth-authorization-server`，声明 `mcp:read mcp:sql mcp:write`。
- 授权码 + PKCE S256；`/oauth/authorize` GET 跳转到中文授权确认页，POST 由前端以 Bearer 个人密钥调用并展示主体、流程、模板与请求范围；请求范围必须是个人密钥范围子集。
- 访问令牌 15 分钟，刷新令牌 30 天且每次轮换；令牌请求必须携带 `resource` 与 `redirect_uri`，支持 Basic/Post 客户端认证或公共客户端。
- 撤销 `/oauth/revoke` 按 family 删除授权；`/mcp` 返回 401 时带 `WWW-Authenticate: Bearer resource_metadata=...`。

## 5. MCP 协议与工具

`McpProtocol` 注册单一 `HttpServletStatelessServerTransport` 于 `/mcp`，`serverInfo` 为 `provid-mcp` `0.1.0`，最大请求体 131072 字节。安全过滤器在进入 Servlet 前用 `TokenService` 认证 Bearer 并把 `Caller` 写入请求属性；长查询通过逐帧写入空白保持连接可写。

`McpTools.Spec` 为每个工具注册名称、描述、输入 JSON Schema、域（data/action/import）与最低 scope；参数校验严格检查必填、未知字段、类型、范围与数组上限。错误统一为结构化 `{ok:false,error,message}`，响应同时提供 text content 与 structuredContent。

工具清单与 Scope 见 README。所有工具调用要求 `mcp:read`；`run_select` 额外要求 `mcp:sql`；`execute_action`（非 dryRun）与 `commit_import` 额外要求 `mcp:write`。预演工具不需要写 scope。

## 6. 数据查询域

### 6.1 方言 SPI

`JdbcDialect` 由 Spring Bean 与 `ServiceLoader` 双重发现，当前实现 PostgreSQL、MySQL/MariaDB、Apache Doris：

- 方言能力矩阵声明原生 RLS、MySQL 兼容模式、托管策略、游标分页等。
- PostgreSQL 支持受限查询、负向行隔离核验与可选托管策略网关；`PostgresPolicyGateway` 仅操作明确委托的表与单角色策略。
- MySQL 默认需要受限视图并验证 `WHERE 隔离列 = ?` 注入；显式 `compat=true` 时允许只读基表由查询计划强制注入区域条件。
- Doris 支持原生行级策略与 `information_schema` / `mv_infos` 血缘解析。

### 6.2 查询计划与权限

`Access.resolve` 统一解析业务主体绑定的数据源、数仓主体、授权数据集与目录摘要；`Principal.visible` 计算字段与指标可见子集；`allowedFields` 根据明细权、SQL 权限与 `Scope` 白名单计算允许的分组维度/筛选字段。

`QueryPlan` 只接受发布字段、指标定义和简单条件，绝不拼接用户原始 SQL；SQL 通过 `QueryPlan.compile` 与绑定参数生成，含行级区域条件、游标定位、排序与限制。结果带 `request_id`、`trace_id`、数据版本、目录版本、隔离模式、覆盖与截断原因，单次响应限制 2 MB。

### 6.3 目录、血缘与全文检索

SQLite 表 `releases`、`release_metrics`、`catalog_fts`（FTS5 trigram）支持大数据集分页搜索；搜索计数只统计可见字段与指标。血缘支持已发布数据集同源上游子图与实库拓扑子图（视图、物化视图、分区、外键），最多 4 跳、节点上限保护。

### 6.4 来源回执与进程内核验

`run_select` 对满足条件（完整、单行、带数据版本、首页无 cursor）的结果签发 `sourceRequestId`。回执写入 SQLite `query_receipts`：`trace_id`、`subject`、`args_json`、结果摘要 `digest`、过期时间（5 分钟），最多保留 2048 条并清理过期记录。

`Queries.verifyReceipt(trace, subject, service, dataset, field, value)` 不依赖进程内缓存或外部 HTTP：

1. 从 SQLite 加载回执并检查有效期与主体；
2. 通过 `DataActors.caller(subject, true)` 重建当前数据域身份；
3. 重新执行原受控 `run_select`，继续经过 SQL 校验、访问控制、审计和行隔离；
4. 比对结果摘要、服务、数据集、单行条件以及目标字段值。

Action `SourceVerifier` 注入 `Queries` 并调用该方法，在预演、正式提交与审批恢复时统一阻断来源变化、凭据撤销或换主体使用。Data 重启不会丢失回执记录。

## 7. 业务动作域

### 7.1 Flow DSL 与发布策略

`Dsl` 读取 `exposure.mcp`、工具名、风险等级、预演开关、幂等键表达式与输入 Schema；`FlowPolicy.validate` 检查：

- 节点/连线结构、单入口、单活动分支、无环、全部节点可达；
- 写入与自定义节点必须为已支持连接器（未实现连接器拒绝发布）；
- `switch` 必须有两路互补标签；
- SQL 与补偿 SQL 经 `SqlCommand.compile` 校验模板和绑定参数，补偿不得是无实际写入的备注；
- `high_risk` 流程每条可达写路径都必须先经过 `approval` 节点。

发布时 `published_versions` 记录不可变 revision 与唯一工具名；编辑或 `PATCH /mcp` 设置会撤回版本回到草稿。`FlowService.plan` 计算版本摘要绑定当前 DSL 与连接配置快照。

### 7.2 执行、审批与幂等

`FlowEngine` 为确定性执行器：节点副作用前通过 `Effects.before` 写入 `effect_log(STARTED)`，确认后更新 `CONFIRMED`；HTTP 调用传递稳定操作号，结果异步或不确定时进入 `RECONCILE`。

- `execution_guard` 以 `(flow, subject, operation_id)` 唯一约束抢占，保存主体、原 keyId、revision、输入摘要、追踪号。
- `idempotency_keys` 与 `execution_guard` 保证相同操作号相同输入回放原执行，输入/版本变化返回冲突；并发提交只创建一次执行。
- 高风险动作在 `approvals` 表生成 `PENDING` 审批单；批准/驳回用条件更新原子抢占，并发批准只有一个成功。
- 批准恢复前 `recheck` 重新解析密钥权限、确认主体未变、重新计算流程/输入计划摘要并执行来源核验；连接在快照中固定，配置变化返回 `PLAN_CHANGED`。
- 正式写入拒绝控制台重放；`RECONCILE` 明确提示人工核对。

### 7.3 连接、SQL 与导入

- `ConnectionRepository` 只存脱敏视图，凭据使用 AAD 绑定到连接 ID 的加密信封；创建/更新后状态为未验证，`ConnectionService.test` 对可达类型执行探测并更新状态。
- 动作 SQL 节点和补偿通过 `SqlCommand` 固定模板与 `PreparedStatement` 类型绑定（`BigDecimal`、`NULL`、含引号文本原样传递），仅接受声明模板与受限占位；默认期望影响一行，数量不符回滚事务。
- 文件导入在 `ImportService` 内存缓存预览 30 分钟，绑定 `subject|keyId` 与模板权限；`AttachmentReader` 仅允许可信 HTTPS 主机的 443 端口、不跟随跳转、限制大小；CSV/XLSX/XLS 解析后校验必填/数字/日期与表头；批次与明细共享同一 SQLite 事务，`import_claims` 保证同一预览幂等，保留文件行号。

## 8. 控制台设计（shadcn/ui）

- **主题**：`src/index.css` 使用 Tailwind v4 `@theme inline` 映射 shadcn CSS 变量（`--background`、`--card`、`--primary`、`--border`、`--ring` 等），保留蓝灰底色与青绿主强调色以及明暗双主题；React Flow 画布、节点边、控件与 Minimap 都读取同一套变量。
- **组件**：`src/components/ui/` 维护 shadcn New York 风格组件（button、card、input、label、textarea、select、dialog、sheet、tabs、switch、table、badge、separator、dropdown-menu），全部基于 Radix 原语与 `cva` 变体。旧仓库手写大样式表与 Ant Design 不再存在。
- **布局**：`AppShell` 提供桌面常驻侧栏、移动端 Sheet 抽屉、顶部栏、快速导航命令面板、主题与用户菜单；侧栏按概览/身份/数据/动作/治理分组，并显示待审批角标。
- **页面**：16 个导航页面、横向流程编辑器、登录页与 OAuth 授权确认页覆盖统一 API；数据表格、弹窗、抽屉、开关、下拉选择、JSON 详情与 Toast 通知均使用统一组件。
- **流程编辑器**：横向最长路径布局（`lib/flow-layout.ts`），160×62 节点卡片与 76×34 开始/结束胶囊；节点库、横向整理、配置面板 JSON 编辑、MCP 设置、来源核验配置、预演/运行与节点追踪；拖动位置与连线保存到 DSL。
- **血缘图谱**：`@xyflow/react` 渲染已发布同源或实库拓扑子图，自动分层、小地图、控件、关系标签与节点详情。

## 9. 部署与运维

- 单 JAR 内嵌前端静态资源与 `THIRD-PARTY.txt`；Dockerfile 多阶段构建，Dockerfile.runtime 复用已验证 JAR；Compose 单卷 `/app/data` 保存 SQLite。
- 健康检查 `GET /api/health` 无需登录；其余管理 API 需要控制台会话；`/mcp` 需要 MCP Bearer 凭据。
- 升级前停写并备份 SQLite 状态文件与主密钥；确认旧密文可解密后再切换程序。回退时保留新状态账本并核对已产生的外部副作用，避免直接用陈旧卷覆盖新业务结果。
- 可选配置 PostgreSQL 托管策略参数、通讯录事件签名密钥、演示模式与附件主机白名单；生产应关闭演示模式并最小化网络暴露。

## 10. 已知边界

- 单实例单活动写入；未实现多副本协调、并行分支恢复与跨系统恰好一次。
- 本轮未连接真实 PostgreSQL/MySQL/Doris 实例执行端到端查询与写入，仅有方言/计划/引擎单元测试与模拟数据域集成测试；托管策略与真实通讯录亦未实库验证。
- 真实 ChatGPT 远程 OAuth 握手与签名附件下载尚未在公网 HTTPS 环境联调；附件预览仅在进程内存保留。
- 来源回执重放会再次执行原受控查询并记录审计；依赖底层数据权限持续有效，不适用于聚合指标、多行、无批次或续页结果。
- 本机 Docker daemon 未启动，本轮未执行容器镜像构建与 Compose 启动验证；Dockerfile 与 Compose 文件按已验证构建流程编写。
