# Provid MCP 交接记录

## 0.1.0 · 2026-12-16

全新仓库 `provid-mcp`，Maven 坐标 `cc.provid:provid-mcp:0.1.0`，Java 根包 `cc.provid.mcp`。本版合并原 Data MCP 与 Action MCP 的能力为统一 MCP 网关，不提供旧双仓库状态迁移；自身状态仅使用 SQLite（WAL）单文件，外部数据源支持 PostgreSQL、MySQL/MariaDB 与 Doris。

### 本轮完成内容

- **统一平台**：`users`/`sessions`/`subjects`/`subject_action_grants`/`subject_import_grants`/`api_keys`/`oauth_grants`/`audit_logs`/`query_receipts` 表；BCrypt-12、HttpOnly Cookie、统一主密钥（字段 AAD 加密 + 状态信封加密）、个人密钥 scope 与主体授权交集、OAuth 授权码 PKCE S256/刷新轮换/重放撤销/Scope 收窄、统一安全过滤与异常输出。
- **数据域**：迁入 PostgreSQL/MySQL/Doris 方言、目录发布与指标、查询计划与行级隔离、全文检索、血缘与通讯录同步；`DataAdminController` 挂载到 `/api/data/**` 并接入统一控制台管理员会话；来源回执落 SQLite `query_receipts`，支持重启后进程内重新核验。
- **动作域**：迁入连接管理、Flow DSL/引擎、发布策略、高风险审批、幂等与执行账本、SQL 模板绑定、附件预览/提交；`ConnectionRepository` 使用 AAD 绑定连接 ID 的加密信封；`SourceVerifier` 改为直接调用数据域 `Queries`。
- **统一 MCP 协议**：`/mcp` 暴露 16 个工具（7 数据 + 5 动作 + 4 文件导入），统一参数校验、Scope 检查、结构化错误与审计；
- **统一 OAuth 2.0**：`/oauth/authorize` 支持个人密钥授权确认、`/oauth/token` 支持授权码与刷新轮换、`/oauth/revoke` 整组撤销、Discovery 与 Protected Resource Metadata 覆盖三个 scope。
- **shadcn/ui 中文控制台**：React 19 + Vite + Tailwind v4 + Radix/shadcn 原语 + @xyflow/react；桌面常驻分组侧栏、移动端抽屉、Cmd/Ctrl+K 快速导航、明暗主题；工作台、MCP 接入指南、主体与权限、个人密钥、用户与目录、数据源、目录与指标、血缘图谱、访问策略、流程管理、横向编辑器、下游连接、审批中心、执行记录、文件导入、审计日志、系统设置与登录/授权页。
- **工程交付**：`deploy/build.sh`、多阶段 `Dockerfile`、`Dockerfile.runtime`、`compose.yaml`、`notices.py`、GitHub Actions CI、Apache-2.0 LICENSE/NOTICE、README/DESIGN/PLAN/验收记录。

### 本地验证

| 检查项 | 结果 |
|---|---|
| 前端 `tsc --noEmit` + `vite build` | 通过 |
| 前端第三方声明与 JAR 内嵌 | 通过（`web/dist/THIRD-PARTY.txt`，58 个 JVM 嵌套依赖清单可生成） |
| Maven 测试 | 25 项通过，0 失败，0 跳过 |
| 单测明细 | `SeriesPolicyTest` 2、`DorisDialectTest` 3、`MysqlDialectTest` 3、`FlowEngineTest` 4、`ExprEvaluatorTest` 3、`SqlCommandTest` 2 |
| 集成测试明细 | `UnifiedIntegrationTest` 5（登录/平台、动作审批幂等权限、文件导入、OAuth、审计）；`DataDomainIntegrationTest` 3（数据域配置、数据 MCP 工具与来源回执持久化、只读 scope 阻断） |
| JAR 运行时检查 | 通过：健康检查、登录、总览、MCP 元数据、数据域/动作域管理接口与静态页面 |
| 无头 Chromium 控制台回归 | 通过：登录、全部路由渲染、新建主体、新建流程进入编辑器、添加节点、保存草稿、移动端抽屉，控制台零错误 |
| 容器镜像/Compose | 未验证：本机 Docker daemon 未启动 |
| 真实外部 PostgreSQL/MySQL/Doris | 未验证：本轮仅执行方言/查询计划单元测试与模拟数仓集成测试 |
| 真实 ChatGPT OAuth/签名附件地址 | 未验证：需要公网 HTTPS 与客户端管理页回调配置 |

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
- SQLite 控制面按单实例设计。回退程序前先停写并保留新状态与外部写入证据，核对已完成动作/导入后再恢复，避免旧快照覆盖新业务结果。
- 动作执行遇到 `RECONCILE` 必须按业务操作号、节点记录与下游凭证人工核对，禁止直接换键重试或重放正式写入。

### 已知边界

- 单实例单活动进程；未实现多副本调度、并行分支恢复与跨系统恰好一次。
- 导入预览缓存仅在内存保留 30 分钟，重启后需重新预览；来源回执持久化但重新核验依赖原数据权限仍有效且数据未变化。
- 未实现外部 OIDC JWT 映射、旧版迁移 CLI、旧 OpenAPI/独立动作路由（已按要求不保留）；RFC/SFTP 等未实现连接器发布时拒绝。
- 下一步优先在具备 Docker 与真实外部数据库的环境完成实库查询/写入与容器回归，再完成公网 OAuth/附件签名地址联调。
