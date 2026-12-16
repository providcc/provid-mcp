# Provid MCP 0.1.0 验收记录

日期：2026-12-16。所有验证使用隔离临时目录/临时 SQLite 文件与本机回环端口，不修改现有 Data MCP 或 Action MCP 仓库与在用服务。

## 1. 构建与自动化测试

| 检查项 | 命令 | 结果 |
|---|---|---|
| 前端类型检查与生产构建 | `pnpm --dir web build`（含 `tsc --noEmit` 与 `vite build`） | 通过，产出 `dist/index.html`、静态资源与 `THIRD-PARTY.txt` |
| 前端第三方声明检查 | `python3 deploy/notices.py` | 通过，`web/dist/THIRD-PARTY.txt` 76,867 字节 |
| 后端测试与打包 | `mvn -B -f server/pom.xml clean verify` | 35 项测试通过，0 失败，0 跳过 |
| JVM 依赖清单 | `python3 deploy/notices.py server/target/provid-mcp-0.1.0.jar <out.json>` | 150 个嵌套 JAR 完成清单输出，JAR 内嵌 `static/index.html` 与 `static/THIRD-PARTY.txt` |

测试类覆盖：

- `UnifiedIntegrationTest`（4）：平台健康检查与工具目录（12 个工具、7/5 域名分布、无导入域且旧 `/api/action/imports/*` 返回 404）、管理员/审计员登录与权限、用户创建/停用；流程发布校验、主体授权、个人密钥 Scope 交集、策略校验与发布、预览与密钥吊销；动作审批恢复、幂等回放、修改输入冲突保护、只读 Scope 阻断、未授权主体拒绝；OAuth Discovery、授权码 PKCE、无效 code/verifier、刷新令牌轮换、旧刷新令牌重放整组撤销、只读授权无法写入、范围超出个人密钥拒绝、撤销；统一审计。
- `DataDomainIntegrationTest`（4）：通过统一控制台会话配置数据源、数仓主体、数据集发布与业务主体绑定；统一 Caller 调用 `search_datasets`、`describe_dataset`、`run_select`、`query_metrics`；单行完整查询签发 `sourceRequestId` 并写入 SQLite `query_receipts`，重新构造 `Queries` 实例验证无内存状态仍能核验通过，错误主体/字段值/区域均拒绝；只有 `mcp:read` 的密钥调用 `run_select` 返回 `INSUFFICIENT_SCOPE`；`data_query` 流程节点在业务主体密钥下经统一数据域查询成功，控制台管理员调用被拒绝。
- `NodeEngineTest`（5）：声明式转换/过滤/字段值映射/合并/拆分/模板/裁剪/返回数据、执行内变量（含 increment）、草稿 `mock_response`/`debug_log` 运行；审批恢复重建变量；节点目录与拒绝节点（gateway/共享变量/脚本类）、写入 SQL 拒绝 SELECT、数据查询模板拒绝、表名非法、异步超时校验；`delay` 有界等待与预演跳过睡眠。
- `NodeFeatureIntegrationTest`（5）：节点目录接口与 `debugOnly`/插件可用性/发布拒绝；异步队列/回调 `WAITING_CALLBACK` 持久化、一次性回调恢复、重复使用 409、伪造 404、等待列表不泄漏令牌；`sub_process` 同步调用、自调用环拒绝、含审批子流程拒绝、子流程重新发布后父审批 `PLAN_CHANGED`；TCP 回显与 HTTP 文件上传/下载；SQLite 夹具上的 `jdbc_write` 单行/批量、`sql_execute` 参数化更新与 SELECT 拒绝。
- `SeriesPolicyTest`（2）：作用域编译、超过 50 个候选表时的可见目录计数、隐藏列不命中搜索。
- `DorisDialectTest`（3）：MySQL URL 内网/公网差异、方言能力矩阵、Doris 原生行级隔离与负向探针校验。
- `MysqlDialectTest`（3）：受限视图行隔离、兼容模式强制注入与宽表列授权校验。
- `FlowEngineTest`（4）：动作模板审批卡点、条件分支单路执行、未实现连接器拒绝报告补偿、审批恢复后续节点执行。
- `ExprEvaluatorTest`（3）：比较/逻辑表达式、字符串拼接与模板占位类型保持。
- `SqlCommandTest`（2）：引号文本/高精度小数/NULL 原样绑定、非法模板与未绑定占位拒绝。

## 2. 本机 JAR 运行时检查

使用临时 SQLite 路径、随机主密钥与端口启动 `server/target/provid-mcp-0.1.0.jar`，验证：

- `GET /api/health` 返回 `{"app":"provid-mcp","status":"ok","version":"0.1.0","state":"ready"}`；
- `POST /api/auth/login` 设置 HttpOnly `pm_session` Cookie；`/api/auth/me` 对未登录返回 `{"user":null}`，登录后返回管理员；`/api/overview`、`/api/mcp/meta` 返回统一统计与 12 工具清单（无文件导入工具域）；
- `/api/data/state`、`/api/data/releases`、`/api/data/directories`、动作域各列表接口与 `/api/audit` 均返回 200；`/api/action/imports/templates` 与 `/api/action/imports/jobs` 返回 404；
- `GET /` 返回内嵌控制台 HTML。

## 3. 无头 Chromium 控制台回归

使用本机 Chromium 与 Playwright 执行桌面 1440×920 与移动 390×844 回归：

- 登录页加载、错误/正确密码登录后进入工作台；
- 遍历路由：工作台、MCP 接入指南、主体与权限、个人密钥、用户与目录、数据源管理、目录与指标、血缘图谱、访问策略、流程管理、下游连接、审批中心、执行记录、审计日志、系统设置，全部渲染成功；导航与 MCP 接入指南不再出现「文件导入」或导入工具；
- 通过 shadcn 弹窗新建业务主体并刷新列表；主体编辑弹窗仅展示动作流程授权（预演/正式执行），无导入模板授权；
- 流程编辑器验证分组折叠节点库默认展开 17 个常用节点、更多节点分组默认收起并可展开/收起，展开「消息队列」后拖拽节点到画布创建成功；验证 `dubbo` 显示需插件且不可拖拽、`mock_response` 标记草稿；拖拽节点到画布空白处按目录默认配置创建节点，拖拽节点到已有连线插入并自动生成上游→新节点→新节点→下游两条连线且保留分支标签；点击节点库不添加节点；保存草稿后接口回读 DSL 验证节点/连线/配置且不包含视图元数据；执行记录页显示「待回调」筛选；
- 撤销/重做与连线标签回归：初始按钮禁用；拖入节点后可撤销/重做；`Ctrl+Z` / `Ctrl+Shift+Z` / `Ctrl+Y` 生效；节点名称连续输入一次撤销整段恢复；选中连线打开「连线」页修改标签并撤销/重做；switch 快捷分支按钮与补偿边警告生效；Delete 删除节点无确认框且关联连线同步移除，一次撤销恢复节点与连线，Toast「撤销」有效；拖动节点后撤销恢复位置；dataSource JSON 编辑撤销/重做与画布徽标同步；保存后脏状态清除，保存后编辑再撤销回保存状态脏状态清除、重做恢复脏状态；浏览器零错误。详细设计见 [EDITOR-HISTORY.md](EDITOR-HISTORY.md)。
- 移动视口打开抽屉导航，显示分组菜单；
- 页面 `pageerror` 与控制台 `error` 收集结果为 0。

节点体系扩展的逐项映射、拒绝清单、插件 SPI 与拖拽交互说明见 [docs/NODE-PLAN.md](NODE-PLAN.md)。

## 4. 本轮未验证项

- 本机 Docker daemon 未启动：未执行 `docker build`、镜像启动与 `docker compose` 启动验证；`Dockerfile`、`Dockerfile.runtime`、`compose.yaml` 已按可构建结构提供。
- 未启动真实 PostgreSQL、MySQL 8.4 或 Doris 实例：数据查询域本轮以方言/计划单元测试与模拟 `WarehouseAdapter` 集成测试验证，未实库探测/绑定/查询/血缘、未实库写入与补偿；`jdbc_write`/`sql_execute` 使用本机 SQLite 夹具验证。
- 未连接真实 Kafka、RabbitMQ、RocketMQ、MQTT、JMS、SMTP、SFTP、FTP 服务端，相关节点通过编译、策略校验与本地模拟/端口测试验证；Dubbo 插件 SPI 未安装真实插件联调。
- 未连接真实企业微信/飞书/钉钉通讯录组织。
- 未在公网 HTTPS 环境验证真实 ChatGPT 远程 OAuth 授权。
- 本地验收不依赖远程 CI；推送后由仓库 GitHub Actions 独立执行前端构建与 Maven 测试。
