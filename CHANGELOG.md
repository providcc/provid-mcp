# Changelog

## Unreleased — 2026-12-16

### 节点体系扩展

- **统一节点目录**：新增 `NodeCatalog` / `NodeSpec` 与 `GET /api/action/node-catalog`，提供 49 个节点的元数据、默认配置、配置 Schema、提示、`debugOnly` 与插件可用性；映射参考 ESB 目录 53 项并拒绝并行网关、全局共享变量、任意脚本与 HTML 页面节点（详见 `docs/NODE-PLAN.md`）。
- **声明式转换与执行内变量**：`mapping`、`field_value_map`、`data_filter`、`data_transform`、`template_render`、`response_crop`、`return_data`、`data_merge`、`data_split`、`variable_set`、`schema_validate`、`xml_json`、`script`、`note`、`switch`；变量仅本次执行可见并支持审批/回调恢复重建。
- **受控数据与写入**：`data_query` 通过统一数据域按业务主体授权执行受控查询；`jdbc_write` 参数化表写入；`postgres`/`mysql`/`doris`/`sql_execute` 仅允许写入 DML 并拒绝 SELECT。
- **协议连接**：`tcp`、`sftp_read`/`sftp_write`、`ftp_read`/`ftp_write`、`file_upload`/`file_download`、`email_send`（SMTP）、`kafka_send`、`rabbitmq_send`、`rocketmq_send`、`mqtt_send`、`jms_send`、`dubbo`（`ConnectorPlugin` SPI）；连接新增类型与加密 `options`。
- **控制与治理**：`sub_process`（已发布版本、版本摘要锁定、防环、深度上限 2）、`async_queue`/`async_callback`（`async_waits`、`WAITING_CALLBACK`、一次性限时回调 `POST /api/action/callbacks/{token}`）、`delay`（有界同步等待）、`mock_response`/`debug_log` 草稿专用发布拒绝、`compensate` 可靠性分类。
- **控制台**：节点库由目录接口动态生成并默认展开，按常用分组与「更多节点」分组折叠（不常用分组默认收起）；仅支持拖拽添加，拖到已有连线插入并连接两端（保留分支标签）；节点卡片使用目录图标/分类；配置面板展示目录说明与快捷字段；连接页支持新连接类型与高级选项；执行记录支持「待回调」；运行面板展示回调路径、令牌与过期时间。
- **测试与文档**：后端测试 35 项（`NodeEngineTest` 5、`NodeFeatureIntegrationTest` 5、`DataDomainIntegrationTest` 4 等）；新增 `docs/NODE-PLAN.md` 并更新 README/DESIGN/PLAN/HANDOFF/ACCEPTANCE 与浏览器拖拽回归记录。

### 模块收敛：移除独立文件导入

- 删除独立「文件导入」模块：控制台页面与导航、模板/批次 REST API、4 个 MCP 导入工具、主体导入模板授权、附件下载器与 POI/CSV 依赖、seed 导入模板、相关环境变量与 SQLite 表（启动时清理遗留表）。`/mcp` 工具缩减为 12 个（7 数据 + 5 动作）。
- 判断不新增导入编排节点：批量附件校验与交互确认不属于单一确定性动作；通用文件传输仍由 `file_download`/`file_upload`、`sftp_*`、`ftp_*` 编排节点提供。
- 测试与文档更新为 35 项后端测试、150 个 JVM 嵌套依赖清单，前端构建与浏览器导航回归同步通过。

### 流程编辑器交互：撤销/重做与连线配置

- 新增 `web/src/lib/flow-history.ts` 历史 reducer 与 `docs/EDITOR-HISTORY.md` 交互设计：文档快照规范化、100 条上限、1200ms 连续输入合并、新操作截断重做分支、拖动落栈、节点及关联连线删除原子撤销、保存基线派生 dirty 状态；执行状态独立于文档。
- 工具栏撤销/重做按钮（悬停显示操作与快捷键）与 `Ctrl/⌘+Z`、`Ctrl/⌘+Shift+Z`、`Ctrl+Y`；输入控件内保留原生文本撤销；删除节点/连线不弹确认并支持 Toast 撤销。
- 配置面板新增「连线」页：编辑/清空连线标签、switch 真/假分支标签快捷按钮、异常/补偿标签连接非补偿节点警告、删除连线。
- 无头 Chromium 回归验证拖入/撤销/重做、快捷键、名称输入合并、连线标签编辑、Delete 删除节点与关联连线恢复、拖动位置恢复、dataSource 恢复、保存/撤销/重做 dirty 状态及 Toast 撤销，均通过且控制台零错误。

## 0.1.0 — 2026-12-16

首个一体化版本，采用 Apache-2.0 许可。

### 核心能力

- **统一 MCP 网关**：单一 `/mcp`（Streamable HTTP）入口提供 12 个工具，包含 7 个数据查询工具与 5 个受控动作工具。
- **统一身份与最小权限**：控制台用户、业务主体、个人访问密钥与 OAuth 2.0 授权统一建模；调用权限按主体授权、密钥 scope 与 OAuth scope 取交集。
- **OAuth 2.0**：授权码 + PKCE S256、访问令牌、30 天刷新令牌轮换与重放检测、整组撤销、个人密钥范围收窄与 Discovery 元数据。
- **SQLite 控制面与加密**：单文件 SQLite（WAL）保存全部平台/数据/动作状态；统一主密钥、AAD 绑定连接凭据加密与版本化状态信封；启动恢复护栏将中断副作用标记为待核对。
- **数据查询域**：PostgreSQL、MySQL/MariaDB、Apache Doris 方言 SPI，受限单表查询与指标口径，目录全文检索与分页，已发布/实库血缘图谱，可选托管行级策略，企业通讯录同步，SQLite 持久化查询来源回执与进程内重新核验。
- **业务动作域**：连接管理、Flow DSL v1.0 横向执行引擎、严格发布校验、高风险强制审批、审批竞争与恢复、主体/流程/操作号持久化幂等、节点副作用意图记录、HTTP 202/异常转 `RECONCILE`、SQL 模板参数绑定与行数约束、补偿防护。
- **中文 shadcn/ui 控制台**：React 19 + Vite + Tailwind CSS v4 + shadcn/Radix 原语 + @xyflow/react；统一登录/导航/主题/移动端抽屉/命令面板；16 个路由页面、横向紧凑流程编辑器与 React Flow 血缘图谱。
- **工程交付**：单 JAR 内嵌前端与第三方声明、构建脚本、Dockerfile/运行镜像 Dockerfile/Compose、CI、测试与中文文档。

### 验证与边界

- 前端类型检查与生产构建通过；35 项后端自动化测试全部通过；本地 JAR 接口检查与无头 Chromium 控制台回归通过。
- 本机 Docker daemon 未启动，未执行容器镜像构建；外部 PostgreSQL/MySQL/Doris 实库、协议服务端与远程 ChatGPT OAuth 尚未实机联调。
