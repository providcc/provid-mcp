# Provid MCP 实施计划与完成情况

目标：将原 Data MCP 与 Action MCP 完全统一为 `provid-mcp` v0.1.0（`cc.provid.mcp`），自身状态仅用 SQLite，外部数据源支持 PostgreSQL，控制台采用 shadcn/ui 并中文优先；不保留旧版兼容或迁移包袱。

## 一、设计确认

- [x] 在独立新仓库 `provid-mcp` 中实现，Maven 坐标 `cc.provid:provid-mcp`，版本 `0.1.0`，Java 21 + Spring Boot 3.5.9 + MCP SDK 1.1.5。
- [x] 单一服务、单一 `/mcp` 入口、一套统一主体/密钥/OAuth 与中文控制台。
- [x] 控制面 SQLite 单文件；外部查询支持 PostgreSQL、MySQL/MariaDB、Apache Doris；动作连接支持 HTTP、Webhook、SOAP、消息通知、PostgreSQL、MySQL/MariaDB、Doris。
- [x] 不包含旧版状态迁移 CLI；升级仅备份/恢复新版本 SQLite 与主密钥。
- [x] 前端使用 React 19 + Vite + Tailwind CSS v4 + shadcn/ui + @xyflow/react，移除 Ant Design 与旧手写组件样式表。

## 二、分阶段实施

| 阶段 | 交付内容 | 状态 |
|---|---|---|
| Stage 1：新仓骨架与平台底座 | 目录结构、Maven 与前端工程、SQLite DDL、统一加密与主密钥、会话、用户、主体、个人密钥、OAuth 数据模型、安全过滤、统一异常处理 | ✅ 完成 |
| Stage 2：Data 域迁入与统一身份接入 | 方言 SPI（PG/MySQL/Doris）、目录发布与指标、查询计划与受保护 SQL、全文检索、血缘、通讯录；`DataActors` 接入统一身份；`DataAdminController` 统一后台 API | ✅ 完成 |
| Stage 3：Action 域迁入与协议合流 | Flow DSL/引擎、连接与加密凭据、发布策略、审批/幂等/执行恢复、SQL 命令；`SourceVerifier` 改为进程内调用；统一 12 工具 MCP 与 6 组管理员接口；统一 OAuth | ✅ 完成 |
| Stage 4：shadcn/ui 中文控制台 | 主题变量与 shadcn 原语、统一 AppShell/移动端抽屉/命令面板/主题、登录与授权页、16 个路由页面、横向流程编辑器、React Flow 血缘图谱 | ✅ 完成 |
| Stage 5：测试、构建与交付物 | 领域/引擎/方言单测 22 项 + Spring 集成测试 13 项（共 35 项）；前端类型检查与生产构建；JAR 运行与浏览器回归；Dockerfile/Compose/build.sh/notices.py/CI 与文档 | ✅ 完成（无法验证项见下） |
| Stage 6：节点体系扩展 | 参考 53 项节点目录逐项映射：49 个声明式节点（入口/连接/转换/控制异步/可靠性）、受限表达式与执行内变量、子流程版本锁定、异步等待/一次性回调、插件 SPI；拒绝并行网关、共享变量、任意脚本与 HTML 页面；分组折叠节点库（常用分组默认展开，不常用分组下方默认收起）且仅拖拽添加、拖到连线插入；`docs/NODE-PLAN.md` | ✅ 完成 |
| Stage 7：模块收敛 | 移除独立文件导入页面、模板/批次 API、4 个 MCP 导入工具、主体导入权限、附件读取与 POI/CSV 依赖，清理相关表与配置；通用文件传输保留为编排节点，不新增导入节点 | ✅ 完成 |
| Stage 8：流程编辑器交互补全 | 撤销/重做历史栈（工具栏、快捷键、输入合并、拖动/删除原子操作、保存基线脏状态、Toast 撤销）；执行状态与文档分离；连线配置标签页（标签编辑、switch 快捷分支、补偿边提示、删除连线）；`docs/EDITOR-HISTORY.md` | ✅ 完成 |
| 后续：实库与远程联调 | 真实 PostgreSQL/MySQL/Doris 端到端查询与写入、Kafka/RabbitMQ/RocketMQ/MQTT/JMS/SMTP/SFTP/FTP 与 Dubbo 插件联调、Docker 构建与 Compose 启动、公网 HTTPS 下 ChatGPT OAuth、真实企业通讯录 | ⏳ 待具备环境后验证 |

## 三、验收结果

- 前端 `tsc --noEmit`、Vite 生产构建通过，JAR 内嵌静态前端与 `THIRD-PARTY.txt`。
- Maven 测试 35 项全部通过（0 失败、0 跳过）：`UnifiedIntegrationTest` 4 项、`DataDomainIntegrationTest` 4 项、`FlowEngineTest` 4 项、`NodeEngineTest` 5 项、`NodeFeatureIntegrationTest` 5 项、`SeriesPolicyTest` 2 项、`DorisDialectTest` 3 项、`MysqlDialectTest` 3 项、`ExprEvaluatorTest` 3 项、`SqlCommandTest` 2 项。
- 本机 JAR 运行检查：`/api/health`、登录、`/api/overview`、`/api/mcp/meta`（12 工具）、`/api/action/node-catalog`、数据域/动作域管理接口与 `/` 静态页面正常；旧导入 API 返回 404。
- 无头 Chromium 控制台回归：登录、15 个导航页面与流程编辑器、新建主体、新建流程进入编辑器、分组折叠节点库（常用分组默认展开、更多节点默认收起）、展开分组后拖拽到画布添加、拖到已有连线插入并保留分支标签、目录默认配置应用、点击节点库不添加节点、撤销/重做（工具栏与快捷键、输入合并、删除节点/连线原子恢复、拖动恢复、dataSource 恢复、保存基线脏状态）、连线标签编辑与 switch 快捷分支、保存草稿、移动端抽屉菜单均通过，控制台零错误。
- 本机未启动 Docker daemon，故未执行容器镜像构建/启动；未连接真实外部 PostgreSQL/MySQL/Doris 实例与协议服务端；未执行远程 ChatGPT OAuth 实机握手。

## 四、未验证边界与下一步

1. 启动 Docker 后执行 `pnpm --dir web install --frozen-lockfile && pnpm --dir web build && mvn -B -f server/pom.xml clean verify`，再执行 `docker build -f deploy/Dockerfile -t provid-mcp:local .` 与 `deploy/compose.yaml` 启动，核对健康检查、登录、静态资源与挂载卷。
2. 准备合成 PostgreSQL/MySQL/Doris 实例，按 README 数据查询配置路径验证探测、数仓主体校验、数据绑定、`run_select` 来源回执与 Action 审批恢复全链路。
3. 配置 HTTPS 公网地址与精确 OAuth 回调，使用真实客户端验证 OAuth 授权码 + PKCE、刷新令牌轮换。
4. 评估是否需要多实例协调、并行流程恢复、外部 OIDC JWT 映射与通讯录真实组织同步；当前版本明确不承诺这些能力。
