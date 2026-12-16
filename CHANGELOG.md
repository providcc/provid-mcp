# Changelog

## 0.1.0 — 2026-12-16

首个一体化版本，采用 Apache-2.0 许可。

### 核心能力

- **统一 MCP 网关**：单一 `/mcp`（Streamable HTTP）入口提供 16 个工具，包含 7 个数据查询工具、5 个受控动作工具与 4 个对话附件导入工具。
- **统一身份与最小权限**：控制台用户、业务主体、个人访问密钥与 OAuth 2.0 授权统一建模；调用权限按主体授权、密钥 scope 与 OAuth scope 取交集。
- **OAuth 2.0**：授权码 + PKCE S256、访问令牌、30 天刷新令牌轮换与重放检测、整组撤销、个人密钥范围收窄与 Discovery 元数据。
- **SQLite 控制面与加密**：单文件 SQLite（WAL）保存全部平台/数据/动作状态；统一主密钥、AAD 绑定连接凭据加密与版本化状态信封；启动恢复护栏将中断副作用标记为待核对。
- **数据查询域**：PostgreSQL、MySQL/MariaDB、Apache Doris 方言 SPI，受限单表查询与指标口径，目录全文检索与分页，已发布/实库血缘图谱，可选托管行级策略，企业通讯录同步，SQLite 持久化查询来源回执与进程内重新核验。
- **业务动作域**：连接管理、Flow DSL v1.0 横向执行引擎、严格发布校验、高风险强制审批、审批竞争与恢复、主体/流程/操作号持久化幂等、节点副作用意图记录、HTTP 202/异常转 `RECONCILE`、SQL 模板参数绑定与行数约束、补偿防护、附件导入事务与幂等提交。
- **中文 shadcn/ui 控制台**：React 19 + Vite + Tailwind CSS v4 + shadcn/Radix 原语 + @xyflow/react；统一登录/导航/主题/移动端抽屉/命令面板；17 个路由页面、横向紧凑流程编辑器与 React Flow 血缘图谱。
- **工程交付**：单 JAR 内嵌前端与第三方声明、构建脚本、Dockerfile/运行镜像 Dockerfile/Compose、CI、测试与中文文档。

### 验证与边界

- 前端类型检查与生产构建通过；25 项后端自动化测试全部通过；本地 JAR 接口检查与无头 Chromium 控制台回归通过。
- 本机 Docker daemon 未启动，未执行容器镜像构建；外部 PostgreSQL/MySQL/Doris 实库与远程 ChatGPT OAuth/签名附件尚未实机联调。
