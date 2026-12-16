# Provid MCP

Provid MCP 是统一的数据查询、受控业务动作与文件导入 MCP 网关，版本 **0.1.0**，采用 [Apache-2.0](LICENSE) 许可。

一个服务、一个 `/mcp` 入口、一把业务主体密钥：管理员在同一个中文控制台中配置数仓数据源、发布数据集与指标、编排带审批的业务流程、管理下游连接与文件导入模板；AI 客户端通过 OAuth 2.0 或个人访问密钥调用 16 个 MCP 工具，所有授权、审批、写入、导入和查询共用同一套主体与审计模型。

> 本仓库是按全新一体化架构实现的新项目，不包含旧版双仓库状态迁移工具。控制面仅使用本地 SQLite 单文件（WAL），外部数据源支持 PostgreSQL、MySQL/MariaDB 与 Apache Doris。

## 快速开始

环境要求：JDK 21、Node.js 24、pnpm 11.7、Python 3.10+（第三方声明脚本）。

```sh
./deploy/build.sh
export PROVID_MCP_MASTER_KEY="$(openssl rand -base64 48 | tr -d '\n')"
read -rs PROVID_MCP_ADMIN_PASSWORD && export PROVID_MCP_ADMIN_PASSWORD
export PROVID_MCP_PUBLIC_URL=http://localhost:8080
java -jar server/target/provid-mcp-0.1.0.jar --server.address=127.0.0.1
```

打开 <http://localhost:8080>，使用管理员账号 `admin` 和上面设置的初始密码登录。首次登录后建议在「系统设置」中修改密码。默认状态数据库为工作目录下的 `data/provid-mcp.db`，请将主密钥和状态库分开妥善保管；同一状态库必须使用同一主密钥，密钥错误时服务会拒绝解密并保留原密文。

也可以构建并运行容器镜像（构建前先执行 `./deploy/build.sh`）：

```sh
docker build -f deploy/Dockerfile.runtime -t provid-mcp:local .
PROVID_MCP_MASTER_KEY="$(openssl rand -base64 48 | tr -d '\n')" \
PROVID_MCP_ADMIN_PASSWORD="replace-with-12-plus-chars" \
docker run --rm -p 127.0.0.1:8080:8080 \
  -e PROVID_MCP_MASTER_KEY -e PROVID_MCP_ADMIN_PASSWORD \
  -e PROVID_MCP_PUBLIC_URL=http://localhost:8080 \
  -v provid_mcp_data:/app/data provid-mcp:local
```

或使用 `docker compose -f deploy/compose.yaml up --build -d`。Dockerfile 是多阶段源码构建，Dockerfile.runtime 使用本机已经验证过的 JAR 打包运行镜像。

前端开发：后端设置 `PROVID_MCP_PUBLIC_URL=http://localhost:5173`（并与浏览器访问地址同源），启动后端后执行 `pnpm --dir web dev`。Vite 代理 `/api`、`/mcp`、`/oauth` 与 `/.well-known` 到 `http://localhost:8080`。

## 配置项

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `PROVID_MCP_PORT` | `8080` | 服务监听端口 |
| `PROVID_MCP_DB_PATH` | `data/provid-mcp.db` | SQLite 状态数据库路径；也可用 `PROVID_MCP_DB_URL` 显式指定 JDBC URL |
| `PROVID_MCP_MASTER_KEY` | *(必填)* | 32 个字符以上的主密钥；用于状态加密与连接凭据字段加密 |
| `PROVID_MCP_ADMIN_PASSWORD` | *(首次初始化必填)* | 首次启动创建 `admin` 管理员的密码，至少 12 个字符 |
| `PROVID_MCP_PUBLIC_URL` | `http://localhost:8080` | 外部访问基址，用于 Origin 校验、OAuth issuer/resource 与回调元数据 |
| `PROVID_MCP_CLIENT` | `provid-mcp-local` | 预注册 OAuth 客户端 ID |
| `PROVID_MCP_REDIRECT` | 空 | 精确的 OAuth 回调地址；留空时关闭 OAuth 授权码签发 |
| `PROVID_MCP_CLIENT_SECRET` | 空 | 可选；留空为公共客户端（PKCE），设置后支持 `client_secret_basic` / `client_secret_post` |
| `PROVID_MCP_FILE_HOSTS` | `files.oaiusercontent.com` | 允许下载对话附件的 HTTPS 主机白名单（英文逗号分隔、精确匹配） |
| `PROVID_MCP_DEMO` | `false` | 显式开启时导入示例草稿流程、连接与导入模板；不会自动发 Key |
| `PROVID_MCP_MANAGED_TARGET` / `PROVID_MCP_MANAGER` / `PROVID_MCP_MANAGER_PASSWORD` | 空 | 可选 PostgreSQL 托管行级策略变更目标，默认关闭 |
| `PROVID_MCP_EVENTS_<来源标识大写>` | 空 | 企业通讯录事件回调签名密钥 |

`PROVID_MCP_PUBLIC_URL`、`PROVID_MCP_CLIENT`、`PROVID_MCP_REDIRECT` 与客户端配置的地址必须完全一致。远程访问请使用 HTTPS 并置于受信任网络与访问控制之后。

## 统一身份与权限模型

- **控制台用户**：用于登录管理界面，密码使用 BCrypt（12 轮）存储，会话为持久化的 HttpOnly Cookie。
- **业务主体（Subject）**：MCP 调用与数据/动作/导入授权的统一承载者，可统一配置数据绑定、流程权限与导入模板权限。
- **个人访问密钥**：绑定一个业务主体，带有 `mcp:read` / `mcp:sql` / `mcp:write` 范围；原文只在创建时显示一次，数据库只存 SHA-256 摘要。
- **OAuth 2.0 授权**：预注册客户端 + 授权码 + PKCE S256，支持访问令牌、30 天刷新令牌轮换、重放检测与整组撤销。授权范围不得超出个人密钥已有范围。

每次请求的有效权限为 **主体策略 ∩ 个人密钥范围 ∩ OAuth 授权范围**：

| Scope | 能力 |
|---|---|
| `mcp:read` | 工具发现、读取目录与结构、指标查询、动作预演、附件预览与查询状态（必需） |
| `mcp:sql` | 受控单表明细查询 `run_select` |
| `mcp:write` | 正式执行动作 `execute_action` 与确认提交导入 `commit_import` |

动作流程权限区分「预演」与「正式执行」；导入模板权限区分「附件预览」与「确认提交」。业务主体停用或密钥吊销后，相关 OAuth 令牌与在途刷新立即失效；审批恢复时还会重新检查原密钥权限、流程版本与来源凭证。

## 统一 `/mcp` 工具（16 个）

服务端以单一无状态 Streamable HTTP 端点 `/mcp` 暴露以下工具。工具元数据包含所需 OAuth scopes 与只读/破坏性注解。

### 数据查询（7）

| 工具 | 最低 Scope | 说明 |
|---|---|---|
| `search_datasets` | `mcp:read` | 搜索当前主体可见的数据集与指标 |
| `describe_dataset` | `mcp:read` | 查看指标口径、授权字段、允许维度与隔离模式 |
| `query_metrics` | `mcp:read` | 按发布定义查询指标，支持周期、对比、游标与完整度检查 |
| `list_databases` | `mcp:read` | 列出当前主体可访问的逻辑命名空间 |
| `list_tables` | `mcp:read` | 列出已发布的表，支持前缀与分页 |
| `describe_table` | `mcp:read` | 查看已授权字段与注释 |
| `run_select` | `mcp:read` + `mcp:sql` | 受控单表明细查询；只接受登记表、字段与简单条件，不转发任意 SQL |

### 业务动作（5）

| 工具 | 最低 Scope | 说明 |
|---|---|---|
| `list_actions` | `mcp:read` | 列出当前主体有权调用的已发布动作 |
| `get_action_schema` | `mcp:read` | 获取动作输入 JSON Schema、风险等级与调用指引 |
| `validate_or_dry_run` | `mcp:read` | 校验输入并预演，不产生外部写入；高风险动作返回审批要求 |
| `execute_action` | `mcp:read` + `mcp:write`（`dryRun=true` 时为 `mcp:read`） | 正式执行；需要稳定幂等键或流程操作号表达式，高风险进入人工审批 |
| `get_execution_status` | `mcp:read` | 按主体隔离查询执行与审批回执 |

### 文件导入（4）

| 工具 | 最低 Scope | 说明 |
|---|---|---|
| `list_import_templates` | `mcp:read` | 列出当前主体获授权的导入模板与列定义 |
| `preview_import` | `mcp:read` | 读取对话附件（CSV / XLSX / XLS）并预览校验结果；工具元数据声明 `openai/fileParams: ["file"]` |
| `commit_import` | `mcp:read` + `mcp:write` | 仅在用户确认后提交有效行；`confirm` 必须为 `true` |
| `get_import_status` | `mcp:read` | 按批次编号查询导入结果（仅原密钥或同一 OAuth 授权可访问） |

数据与动作工具都绑定同一业务主体。`run_select` 对完整、单行、带数据版本的首页结果签发 `sourceRequestId`；动作 DSL 配置 `dataSource` 后，预演、正式提交与审批恢复时都会在**进程内**重新按当前授权执行原查询并比对结果摘要，取代跨服务 HTTP 回调，也不要求共享 `MCP_SERIES_SECRET`。

## 控制台

控制台使用 **React 19 + Vite + Tailwind CSS v4 + shadcn/ui（Radix 原语）+ @xyflow/react**，沿用蓝灰底色、青绿主强调色与明暗双主题，全部界面中文优先。桌面端保留常驻分组侧栏，移动端使用抽屉导航，支持 `Ctrl/⌘ + K` 快速导航。

- **概览与接入**：工作台、MCP 接入指南
- **身份与权限**：主体与权限、个人密钥、用户与目录
- **数据查询**：数据源管理、目录与指标、血缘图谱、访问策略
- **业务动作**：流程管理、横向紧凑流程编辑器、下游连接、审批中心、执行记录、文件导入
- **治理与系统**：统一审计日志、系统设置

流程编辑器沿用从左到右的横向编排，节点为 160 × 62 的紧凑卡片（开始/结束为 76 × 34 胶囊），支持拖动保存、横向整理、分组折叠且默认展开的节点库、JSON 配置面板、MCP 发布设置、预演/正式运行与节点追踪。节点库由统一目录 `GET /api/action/node-catalog` 驱动，分组展示：入口触发、常用连接与写入、常用转换与控制默认展开，更多转换、文件传输、消息队列、外部协议与扩展、异步与延时、调试与说明、可靠性等不常用分组放在下方并默认收起。仅支持拖拽添加：拖到画布空白处按落点创建节点，拖到已有连线上会插入该连线并自动连接两端（保留分支标签）。血缘图谱同样使用 `@xyflow/react`，支持已发布同源血缘和实库拓扑两种模式。

## 节点体系与协议连接

节点目录共 49 个节点，覆盖入口、系统连接、声明式转换、控制与异步、可靠性补偿五类；`docs/NODE-PLAN.md` 记录了参考 ESB 目录 53 项节点的逐项映射与拒绝清单。核心能力：

- **声明式转换**：字段映射、字段值转换、受限表达式、模板渲染、数据清洗、过滤、合并、拆分、裁剪、返回数据、Schema 校验、XML/JSON 转换、说明文字与执行内变量（`variable_set` 仅本次执行可见，审批/异步恢复自动重建）。
- **受控读写**：`jdbc_write` 按表列映射参数化写入（单行/批量上限），`postgres`/`mysql`/`doris`/`sql_execute` 仅允许写入 DML 并拒绝 SELECT；`data_query` 经统一数据域 `Queries.run_select` 与业务主体授权执行受控单表查询。
- **协议连接**：HTTP/SOAP、人工审批、TCP、SFTP/FTP 文件读写、HTTP 文件上传/下载、SMTP 邮件、钉钉/企业微信/飞书通知、Kafka、RabbitMQ、RocketMQ、MQTT、JMS；连接支持非明文 `options` 保存协议参数。Dubbo 通过可选 `ConnectorPlugin` SPI（`ServiceLoader`）接入，未安装插件时发布校验返回 `CONNECTOR_PLUGIN_REQUIRED`。
- **受治理异步**：`async_queue`/`async_callback` 持久化等待凭据并挂起为 `WAITING_CALLBACK`，通过一次性限时令牌回调 `POST /api/action/callbacks/{token}` 恢复；重复使用、过期与伪造令牌均被拒绝。
- **子流程与治理**：`sub_process` 仅调用已发布版本、锁定子流程版本摘要（子流程重发布触发 `PLAN_CHANGED`）、禁止环与嵌套超过 2 层、禁止子流程包含审批/异步/补偿/调试节点；`mock_response`/`debug_log` 为草稿专用，发布校验拒绝。
- **纯受限表达式**：`switch`、过滤、映射等仅使用无副作用的受限 `ExprEvaluator`，不执行任意 Java/Python/JS/Shell 脚本，不提供并行网关/任意扇出、跨执行共享变量或 HTML 页面节点。

## 数据查询配置路径

1. 在「数据源管理」登记 PostgreSQL / MySQL / Doris 连接（`host`、`port`、`database`）并探测表结构。
2. 在「访问策略」创建数仓主体：填写数据库登录名、密码、区域范围、是否允许明细、可选 MySQL 兼容模式与字段/维度白名单 `scopes`。保存前会按只读最小可见权限校验连接与隔离策略。
3. 在「目录与指标」发布数据集：数据集格式为 `命名空间.表名`，选择发布字段、隔离列、主键、不可变批次字段与指标定义 JSON。
4. 在「访问策略」为业务主体添加数据绑定：选择数仓主体与已发布数据集。绑定成功后，该主体即可通过 MCP 使用数据查询工具。

数据隔离要点：

- **PostgreSQL / Doris**：依赖数据库原生行级策略；校验失败或缺少隔离列时区域主体拒绝访问。支持可选托管策略预览与应用（需显式配置管理凭据）。
- **MySQL / MariaDB**：默认要求受限视图并通过负向探针核验行隔离；显式兼容模式允许经校验的只读基表，由 `QueryPlan` 强制注入 `WHERE 隔离列 = ?`。兼容模式下无隔离列仅允许 `region="*"` 的显式全量主体。
- 主体或令牌无明细权时，默认不开放分组维度，仅保留受约束的区域筛选；可按数据集通过 `dimensions` 与 `filters` 白名单显式授权。
- 搜索结果、目录计数与分页仅基于可见元数据；缺少隔离列的区域主体无法获得可见资产。

## 业务动作与审批

1. 在「流程管理」新建流程，在编辑器配置节点、连线、输入 Schema、风险等级与 MCP 工具名。
2. 点击「校验并发布」：系统校验 Flow DSL v1.0、连接器支持范围、单活动分支、无环、可达性、工具名唯一性，以及高风险流程所有可达写入路径是否经过审批节点。编辑或修改 MCP 设置会使流程回到草稿，需要重新发布。
3. 在「主体与权限」中为业务主体授予流程的预演/执行权限，并签发相应 scope 的密钥。
4. 客户端先调用 `validate_or_dry_run` 再调用 `execute_action`，提供稳定业务幂等键；高风险流程返回 `WAITING_APPROVAL`。管理员在「审批中心」批准后，执行从审批节点恢复并重新校验计划、密钥权限与来源凭证。
5. 正式写入使用主体、流程与操作号作为幂等范围：同操作号同输入返回原执行，不同输入返回冲突，并发提交只创建一次执行。节点副作用前记录执行意图；下游返回 HTTP 202 或异常中断时进入 `RECONCILE` 待核对状态，禁止直接重放正式写入。

支持 HTTP、Webhook、SOAP、消息通知、邮件、PostgreSQL、MySQL/MariaDB、Doris、TCP、SFTP、FTP、Kafka、RabbitMQ、RocketMQ、MQTT、JMS 与 `ConnectorPlugin` 插件节点（如 Dubbo），以及声明式映射/转换、执行内变量、子流程、异步队列/回调、条件路由、人工审批、有界延时和补偿节点。SQL 写节点与补偿使用固定模板和参数绑定，默认要求影响一行，数量不符时回滚；查询节点只通过统一数据域执行。RFC（SAP）等需要扩展驱动或插件的连接可在草稿保留，发布时被拒绝；并行网关、共享变量、任意脚本与 HTML 页面节点不在支持范围。

## 文件导入

文件导入不再提供控制台上传入口或 OpenAPI 上传接口，统一通过对话附件与 MCP 完成：

1. 在「文件导入」创建模板，定义列名、中文标签、必填与类型（文本 / 数字 / 日期）。
2. 在「主体与权限」为业务主体勾选该模板的预览/提交权限。
3. 客户端在对话中附加 CSV（UTF-8）、XLSX 或 XLS 文件，调用 `preview_import`；只有可信 HTTPS 主机（`PROVID_MCP_FILE_HOSTS`）、443 端口且不跟随跳转的临时下载地址会被接受，单文件上限 10 MiB、最多 5 万行。
4. 用户明确确认后调用 `commit_import`；导入批次和明细在同一事务提交，保留原表头与文件行号，重复提交返回同一批次。预览保存在内存中 30 分钟并绑定当前授权，重启后需重新预览。
5. 导入完成仅代表本地批次与明细已共同落库，外部业务系统投递需另行配置业务流程。

## 安全与部署要点

- 控制面状态使用 SQLite（WAL）单文件，单实例部署；停写后备份状态文件与主密钥。外部网络调用不在 SQLite 事务内执行。
- 主密钥派生 AES-256-GCM 密钥；下游连接凭据使用 AAD 绑定到连接 ID 的版本化信封（`v1:`）存储，状态控制快照采用带版本号的 sealed 信封。
- 统一安全过滤器负责同源 Origin 校验、请求体大小限制、安全响应头、`/api/**` 会话鉴权、`/mcp` Bearer 凭据解析与 `/.well-known` OAuth 元数据。控制台会话与 MCP 凭据完全隔离。
- 不提供默认主密钥、默认管理员密码、固定开发口令、日志引导 Key 或自动签发密钥。错误主密钥会拒绝启动。
- 前端第三方声明随静态资源进入 JAR；`deploy/notices.py` 可进一步生成 JVM 嵌套依赖清单与许可证声明。

## 本地验证

```sh
pnpm --dir web install --frozen-lockfile
pnpm --dir web build
mvn -B -f server/pom.xml clean verify
python3 deploy/notices.py
```

当前仓库包含 **36 项后端自动化测试**（22 项领域/方言/引擎单测 + 14 项 Spring 集成测试），覆盖统一登录与会话、主体/密钥权限交集、OAuth PKCE/刷新轮换/重放撤销/Scope 收窄、16 工具目录与调用、动作审批/幂等/撤回/权限拒绝/密钥吊销、文件导入预览与提交、统一审计、数据域作用域策略与来源回执 SQLite 持久化，以及扩展节点目录、声明式转换、执行内变量、审批/异步回调恢复、子流程版本锁定与护栏、TCP、HTTP 文件传输、JDBC 表写入/SQL 写入、插件缺失拒绝等。前端 `tsc --noEmit` 与 Vite 生产构建通过，并已完成本地 JAR 启动、接口与无头 Chromium 控制台回归（分组折叠节点库、拖拽添加、拖到连线插入）。

详细验收记录与未验证边界见 [docs/ACCEPTANCE.md](docs/ACCEPTANCE.md)、[docs/NODE-PLAN.md](docs/NODE-PLAN.md)、[HANDOFF.md](HANDOFF.md)、[DESIGN.md](DESIGN.md) 和 [PLAN.md](PLAN.md)。

## 当前能力边界

- 单实例单活动进程：不支持多副本调度、并行流程分支恢复与跨系统恰好一次保证。
- 外部数据源实库回归（PostgreSQL/MySQL/Doris）在本轮仅完成方言与查询计划单元测试及服务层集成测试，未在本机连接真实数据库执行；Kafka/RabbitMQ/RocketMQ/MQTT/JMS/SMTP/SFTP/FTP 等协议节点与 Dubbo 插件未连接真实服务端联调。本轮也未执行 Docker 镜像构建（本机 Docker daemon 未启动）。
- 真实 ChatGPT 远程 OAuth 连接与签名附件下载地址需要在具备 HTTPS 公网地址和客户端管理页回调地址的环境中验证。
- 来源回执有效期 5 分钟、最多保留 2048 条，仅支持带数据版本的完整单行明细调用；回执持久化在 SQLite 但重新核验依赖原数据授权仍有效且数据未变化。
- 企业通讯录来源支持配置与同步流程，但本轮未连接真实企业微信/飞书/钉钉组织验证。
