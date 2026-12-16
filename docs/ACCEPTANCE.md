# Provid MCP 0.1.0 验收记录

日期：2026-12-16。所有验证使用隔离临时目录/临时 SQLite 文件与本机回环端口，不修改现有 Data MCP 或 Action MCP 仓库与在用服务。

## 1. 构建与自动化测试

| 检查项 | 命令 | 结果 |
|---|---|---|
| 前端类型检查与生产构建 | `pnpm --dir web build`（含 `tsc --noEmit` 与 `vite build`） | 通过，产出 `dist/index.html`、静态资源与 `THIRD-PARTY.txt` |
| 前端第三方声明检查 | `python3 deploy/notices.py` | 通过，`web/dist/THIRD-PARTY.txt` 76,867 字节 |
| 后端测试与打包 | `mvn -B -f server/pom.xml clean verify` | 25 项测试通过，0 失败，0 跳过 |
| JVM 依赖清单 | `python3 deploy/notices.py server/target/provid-mcp-0.1.0.jar <out.json>` | 58 个嵌套 JAR 完成清单输出，JAR 内嵌 `static/index.html` 与 `static/THIRD-PARTY.txt` |

测试类覆盖：

- `UnifiedIntegrationTest`（5）：平台健康检查与工具目录（16 个工具、7/5/4 域名分布）、管理员/审计员登录与权限、用户创建/停用；流程发布校验、主体授权、个人密钥 Scope 交集、策略校验与发布、预览与密钥吊销；动作审批恢复、幂等回放、修改输入冲突保护、只读 Scope 阻断、未授权主体拒绝；MCP 文件导入 CSV/XLS/XLSX 预览与提交、确认参数、预览归属隔离；OAuth Discovery、授权码 PKCE、无效 code/verifier、刷新令牌轮换、旧刷新令牌重放整组撤销、只读授权无法写入、范围超出个人密钥拒绝、撤销；统一审计与附件主机安全检查。
- `DataDomainIntegrationTest`（3）：通过统一控制台会话配置数据源、数仓主体、数据集发布与业务主体绑定；统一 Caller 调用 `search_datasets`、`describe_dataset`、`run_select`、`query_metrics`；单行完整查询签发 `sourceRequestId` 并写入 SQLite `query_receipts`，重新构造 `Queries` 实例验证无内存状态仍能核验通过，错误主体/字段值/区域均拒绝；只有 `mcp:read` 的密钥调用 `run_select` 返回 `INSUFFICIENT_SCOPE`。
- `SeriesPolicyTest`（2）：作用域编译、超过 50 个候选表时的可见目录计数、隐藏列不命中搜索。
- `DorisDialectTest`（3）：MySQL URL 内网/公网差异、方言能力矩阵、Doris 原生行级隔离与负向探针校验。
- `MysqlDialectTest`（3）：受限视图行隔离、兼容模式强制注入与宽表列授权校验。
- `FlowEngineTest`（4）：动作模板审批卡点、条件分支单路执行、未实现连接器拒绝报告补偿、审批恢复后续节点执行。
- `ExprEvaluatorTest`（3）：比较/逻辑表达式、字符串拼接与模板占位类型保持。
- `SqlCommandTest`（2）：引号文本/高精度小数/NULL 原样绑定、非法模板与未绑定占位拒绝。

## 2. 本机 JAR 运行时检查

使用临时 SQLite 路径、随机主密钥与端口启动 `server/target/provid-mcp-0.1.0.jar`，验证：

- `GET /api/health` 返回 `{"app":"provid-mcp","status":"ok","version":"0.1.0","state":"ready"}`；
- `POST /api/auth/login` 设置 HttpOnly `pm_session` Cookie；`/api/auth/me` 对未登录返回 `{"user":null}`，登录后返回管理员；`/api/overview`、`/api/mcp/meta` 返回统一统计与 16 工具清单；
- `/api/data/state`、`/api/data/releases`、`/api/data/directories`、动作域各列表接口与 `/api/audit` 均返回 200；
- `GET /` 返回内嵌控制台 HTML。

## 3. 无头 Chromium 控制台回归

使用本机 Chromium 与 Playwright 执行桌面 1440×920 与移动 390×844 回归：

- 登录页加载、错误/正确密码登录后进入工作台；
- 遍历路由：工作台、MCP 接入指南、主体与权限、个人密钥、用户与目录、数据源管理、目录与指标、血缘图谱、访问策略、流程管理、下游连接、审批中心、执行记录、文件导入、审计日志、系统设置，全部渲染成功；
- 通过 shadcn 弹窗新建业务主体并刷新列表；
- 通过弹窗新建流程并进入横向流程编辑器，打开节点库添加节点，保存草稿成功并显示草稿状态；
- 移动视口打开抽屉导航，显示分组菜单；
- 页面 `pageerror` 与控制台 `error` 收集结果为 0。

## 4. 本轮未验证项

- 本机 Docker daemon 未启动：未执行 `docker build`、镜像启动与 `docker compose` 启动验证；`Dockerfile`、`Dockerfile.runtime`、`compose.yaml` 已按可构建结构提供。
- 未启动真实 PostgreSQL、MySQL 8.4 或 Doris 实例：数据查询域本轮以方言/计划单元测试与模拟 `WarehouseAdapter` 集成测试验证，未实库探测/绑定/查询/血缘、未实库写入与补偿。
- 未连接真实企业微信/飞书/钉钉通讯录组织。
- 未在公网 HTTPS 环境验证真实 ChatGPT 远程 OAuth 授权与签名附件临时地址下载。
- 本地验收不依赖远程 CI；推送后由仓库 GitHub Actions 独立执行前端构建与 Maven 测试。
