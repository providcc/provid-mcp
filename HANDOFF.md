# Provid MCP 交接记录

## 流程编辑器撤销/重做与连线配置 · 2026-12-16

- 交互设计见 `docs/EDITOR-HISTORY.md`：撤销/重做作用于 `FlowDocument`（节点、连线、dataSourceText），不包含视图态、执行高亮与独立保存的 MCP 设置。
- 新增 `web/src/lib/flow-history.ts` 纯 reducer 历史栈：最多 100 条规范化快照、连续文本编辑 1200ms 合并、新操作截断重做分支、节点拖动落栈、节点与关联连线删除单步原子恢复。
- `studio.tsx` 改为 reducer 文档状态 + 独立 `stepStatus` 运行态；`dirty` 由保存基线键比较派生，保存成功仅登记保存时键，撤销回已保存状态自动清除未保存提示。
- 工具栏新增撤销/重做按钮（tooltip 显示操作名称与快捷键），支持 `Ctrl/⌘+Z`、`Ctrl/⌘+Shift+Z`、`Ctrl+Y`；输入控件内保留原生撤销。
- 配置面板新增「连线」标签页：连线标签编辑、switch 真/假分支标签快捷按钮、补偿边标签警告、删除连线；删除节点/连线不再弹确认框，Toast 提供撤销按钮。
- 无头 Chromium 回归覆盖 9 组撤销/重做与连线编辑场景，控制台零错误；后端测试保持 35 项通过。

## 模块收敛：移除独立文件导入 · 2026-12-16

独立文件导入模块与动作编排割裂，且批量附件校验/交互确认不适合作为单活动分支的确定性节点，因此直接移除，不新增 `file_import` 编排组件。

- **移除范围**：控制台「文件导入」页面与路由；`/api/action/imports/templates`、`/api/action/imports/jobs` 接口；4 个 MCP 工具（`list_import_templates`、`preview_import`、`commit_import`、`get_import_status`）；主体导入模板授权与前端授权界面；`ImportService`、`AttachmentReader`、`PROVID_MCP_FILE_HOSTS`、seed 导入模板、POI/CSV 依赖及旧导入数据表（启动时删除遗留表）。
- **保留能力**：通用文件传输仍作为编排节点提供（`file_download` / `file_upload`、`sftp_read` / `sftp_write`、`ftp_read` / `ftp_write`）；`/mcp` 工具缩减为 12 个（7 数据 + 5 动作）；主体仍按流程配置预演/执行授权。
- **测试与文档**：后端 35 项测试通过；前端构建通过；文档同步更新工具数量、页面与权限说明。

## 节点体系扩展 · 2026-12-16

在 0.1.0 基础上新增统一节点体系：`NodeCatalog`/`NodeSpec` 为权威契约，`GET /api/action/node-catalog` 向控制台输出元数据、默认配置、配置 Schema、提示、`debugOnly` 与插件可用性。

- **覆盖范围**：49 个节点（3 入口 + 23 连接器 + 16 转换 + 6 控制/异步 + 1 可靠性），逐项映射参考 ESB 目录 53 项；拒绝并行网关/任意扇出、跨执行共享变量、任意 Java/Python/JS/Shell/Exec 脚本与 HTML 页面节点，详见 `docs/NODE-PLAN.md`。
- **新增执行能力**：声明式转换/过滤/合并/拆分/模板/裁剪/字段值映射/变量、`jdbc_write`、`sql_execute`（仅写 DML）、`data_query`（经统一数据域 `Queries.run_select`，按业务主体授权执行）、TCP、SFTP/FTP、HTTP 文件上传/下载、SMTP 邮件、Kafka/RabbitMQ/RocketMQ/MQTT/JMS、Dubbo 插件 SPI、`delay`、`sub_process`（已发布版本锁定、嵌套上限 2、禁止环/审批/异步/补偿/调试节点）、`async_queue`/`async_callback`（`async_waits` 持久化、`WAITING_CALLBACK`、一次性限时回调令牌与恢复）、`mock_response`/`debug_log`（草稿专用，发布校验拒绝）。
- **协议连接**：`ConnectionService` 扩展连接类型与 `options`（以加密连接配置保存）；连接测试支持 HTTP/JDBC/TCP 与协议端口探测。
- **控制台**：节点库由目录接口生成并默认展开，按分组折叠（入口触发、常用连接与写入、常用转换与控制默认展开，更多转换/文件传输/消息队列/外部协议与扩展/异步与延时/调试与说明/可靠性置于下方并默认收起）；仅支持拖拽添加，拖到画布空白处按落点创建，拖到已有连线插入并连接两端（保留分支标签，异常/补偿边不拆线）；配置面板增加目录提示与快捷字段；运行面板展示回调路径/一次性令牌/过期时间；执行记录支持 `WAITING_CALLBACK`「待回调」筛选；连接页支持新连接类型与高级选项 JSON。
- **测试**：后端 35 项（`NodeEngineTest` 5 项、`NodeFeatureIntegrationTest` 5 项、`DataDomainIntegrationTest` 4 项等），前端构建与 Playwright 拖拽回归通过。

## 0.1.0 · 2026-12-16

全新仓库 `provid-mcp`，Maven 坐标 `cc.provid:provid-mcp:0.1.0`，Java 根包 `cc.provid.mcp`。本版合并原 Data MCP 与 Action MCP 的能力为统一 MCP 网关，不提供旧双仓库状态迁移；自身状态仅使用 SQLite（WAL）单文件，外部数据源支持 PostgreSQL、MySQL/MariaDB 与 Doris。

### 本轮完成内容

- **统一平台**：`users`/`sessions`/`subjects`/`subject_action_grants`/`api_keys`/`oauth_grants`/`audit_logs`/`query_receipts` 表；BCrypt-12、HttpOnly Cookie、统一主密钥（字段 AAD 加密 + 状态信封加密）、个人密钥 scope 与主体授权交集、OAuth 授权码 PKCE S256/刷新轮换/重放撤销/Scope 收窄、统一安全过滤与异常输出。
- **数据域**：迁入 PostgreSQL/MySQL/Doris 方言、目录发布与指标、查询计划与行级隔离、全文检索、血缘与通讯录同步；`DataAdminController` 挂载到 `/api/data/**` 并接入统一控制台管理员会话；来源回执落 SQLite `query_receipts`，支持重启后进程内重新核验。
- **动作域**：迁入连接管理、Flow DSL/引擎、发布策略、高风险审批、幂等与执行账本、SQL 模板绑定；`ConnectionRepository` 使用 AAD 绑定连接 ID 的加密信封；`SourceVerifier` 改为直接调用数据域 `Queries`。
- **统一 MCP 协议**：`/mcp` 暴露 12 个工具（7 数据 + 5 动作），统一参数校验、Scope 检查、结构化错误与审计；
- **统一 OAuth 2.0**：`/oauth/authorize` 支持个人密钥授权确认、`/oauth/token` 支持授权码与刷新轮换、`/oauth/revoke` 整组撤销、Discovery 与 Protected Resource Metadata 覆盖三个 scope。
- **shadcn/ui 中文控制台**：React 19 + Vite + Tailwind v4 + Radix/shadcn 原语 + @xyflow/react；桌面常驻分组侧栏、移动端抽屉、Cmd/Ctrl+K 快速导航、明暗主题；工作台、MCP 接入指南、主体与权限、个人密钥、用户与目录、数据源、目录与指标、血缘图谱、访问策略、流程管理、横向编辑器、下游连接、审批中心、执行记录、审计日志、系统设置与登录/授权页。
- **工程交付**：`deploy/build.sh`、多阶段 `Dockerfile`、`Dockerfile.runtime`、`compose.yaml`、`notices.py`、GitHub Actions CI、Apache-2.0 LICENSE/NOTICE、README/DESIGN/PLAN/验收记录。

### 本地验证

| 检查项 | 结果 |
|---|---|
| 前端 `tsc --noEmit` + `vite build` | 通过 |
| 前端第三方声明与 JAR 内嵌 | 通过（`web/dist/THIRD-PARTY.txt`，150 个 JVM 嵌套依赖清单可生成） |
| Maven 测试 | 35 项通过，0 失败，0 跳过 |
| 单测明细 | `SeriesPolicyTest` 2、`DorisDialectTest` 3、`MysqlDialectTest` 3、`FlowEngineTest` 4、`NodeEngineTest` 5、`ExprEvaluatorTest` 3、`SqlCommandTest` 2 |
| 集成测试明细 | `UnifiedIntegrationTest` 4（平台/登录/12 工具与旧导入接口 404、动作审批幂等权限、OAuth、统一审计）；`DataDomainIntegrationTest` 4（数据域配置、MCP 工具与来源回执持久化、只读 scope 阻断、`data_query` 节点主体授权与控制台拒绝）；`NodeFeatureIntegrationTest` 5（节点目录与发布护栏、异步回调恢复、子流程版本锁定与护栏、TCP 与 HTTP 文件传输、SQLite JDBC 写入） |
| JAR 运行时检查 | 通过：健康检查、登录、总览、MCP 元数据、`/api/action/node-catalog`、数据域/动作域管理接口与静态页面 |
| 无头 Chromium 控制台回归 | 通过：登录、全部路由渲染、分组折叠节点库（默认展开 17 个常用节点，展开后共 49 项）、拖拽添加节点、拖到已有连线插入并连接两端且保留分支标签、`dubbo` 不可拖拽/草稿节点标记、目录默认配置应用、点击节点库不添加节点、撤销/重做（工具栏与快捷键、输入合并、删除节点/连线及 Toast 撤销、拖动位置恢复、dataSource 恢复、保存基线脏状态）、连线标签编辑与 switch 快捷分支、保存草稿、移动端抽屉，控制台零错误 |
| 容器镜像/Compose | 未验证：本机 Docker daemon 未启动 |
| 真实外部 PostgreSQL/MySQL/Doris 与协议服务 | 未验证：第三方协议节点与 Dubbo 插件未连接真实服务端；JDBC 写入使用本机 SQLite 夹具验证 |
| 真实 ChatGPT OAuth | 未验证：需要公网 HTTPS 与客户端管理页回调配置 |

### 复跑入口

```sh
pnpm --dir web install --frozen-lockfile
pnpm --dir web build
mvn -B -f server/pom.xml clean verify
python3 deploy/notices.py
./deploy/build.sh
```

启动本地 JAR 需要设置 `PROVID_MCP_MASTER_KEY`（至少 32 字符）与 `PROVID_MCP_ADMIN_PASSWORD`（至少 12 字符）；可选 `PROVID_MCP_DB_PATH`、`PROVID_MCP_PUBLIC_URL`、`PROVID_MCP_REDIRECT` 等，详见 README。

### 升级、备份与回退

- 本项目为 v0.1.0 全新架构，不支持旧 Data MCP/Action MCP 数据库直接迁移或在旧卷上升级。
- 升级或重启前备份 SQLite 状态文件（含 `-wal`/`-shm` 或一致性快照）与 `PROVID_MCP_MASTER_KEY`；缺少或错误主密钥会拒绝解密，不会覆盖原密文。
- SQLite 控制面按单实例设计。回退程序前先停写并保留新状态与外部写入证据，核对已完成动作后再恢复，避免旧快照覆盖新业务结果。
- 动作执行遇到 `RECONCILE` 必须按业务操作号、节点记录与下游凭证人工核对，禁止直接换键重试或重放正式写入。

### 已知边界

- 单实例单活动进程；未实现多副本调度、并行分支恢复与跨系统恰好一次。
- 来源回执持久化但重新核验依赖原数据权限仍有效且数据未变化。
- 未实现外部 OIDC JWT 映射、旧版迁移 CLI、旧 OpenAPI/独立动作路由（已按要求不保留）；拒绝并行网关、共享变量、任意脚本与 HTML 页面节点，详见 `docs/NODE-PLAN.md`。Dubbo 需安装 `ConnectorPlugin` 插件；RFC（SAP）、Oracle、SQL Server 等需扩展驱动，未具备时发布校验拒绝。
- 下一步优先在具备 Docker 与真实外部数据库/消息中间件/邮件/文件服务端的环境完成实库与协议联调、容器回归，再完成公网 OAuth 联调。
