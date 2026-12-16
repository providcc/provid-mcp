# 节点体系扩展方案与实现记录

日期：2026-12-16 · 版本：Provid MCP 0.1.0

本轮以参考 ESB 节点目录（53 个 `P_ESBProcessModuleItem` 条目）为能力清单，沿用 Provid MCP 的受治理、确定性执行模型扩展节点体系。参考文件仅作为元数据参考（其中仅 `ExecNode` 带有示例脚本配置）；未移植任意脚本、并行网关、全局可变状态或 HTML 页面节点。

## 1. 设计原则

- **声明式 DSL 与统一契约**：`NodeCatalog` / `NodeSpec`（`server/src/main/java/cc/provid/mcp/action/core/NodeCatalog.java`）是后端校验、执行器、发布校验与前端控制台的唯一节点契约；`GET /api/action/node-catalog` 输出元数据、`defaultConfig`、`configSchema`、`hints`、`debugOnly`、`requiresPlugin` 与运行时 `available`。
- **受治理执行**：保留审批卡点、Dry-Run、单活动分支、幂等与操作号、副作用意图/确认账本、异常进入 `RECONCILE`、补偿、来源核验、统一审计与连接凭据加密。
- **不引入不安全能力**：拒绝并行网关/任意扇出、跨执行共享可变变量、任意 Java/Python/JS/Shell 脚本与 HTML 页面节点；表达式仅使用受限 `ExprEvaluator`（比较、逻辑、路径读取、字符串拼接与模板）。
- **明确的执行边界**：所有外部调用有超时、大小上限与受控重试语义；异常/未确认结果不自动重发，交由执行账本核对或补偿。

## 2. 参考节点映射（53 项）

| # | 参考 nodeType / 名称 | 处理 | Provid MCP 节点 |
|---|---|---|---|
| 0 | `apiNode` / Restful API | 已覆盖 | `http`（连接或静态 URL、方法、模板请求体、响应提取） |
| 1 | `dubbo` / Dubbo | 已覆盖（插件） | `dubbo`，经 `ConnectorPlugin` SPI 可选加载；未安装插件时发布校验拒绝 |
| 2 | `variableRuleNode` / 变量设置 | 已覆盖（执行内） | `variable_set`（set / increment / append / merge，仅本次执行可见） |
| 3 | `webService` / WebService | 已覆盖 | `soap` |
| 4 | `tcpNode` / TCP/IP 消息 | 已覆盖 | `tcp`（受限大小，可选读取响应） |
| 5 | `manualConfirmNode` / 人工审批 | 已覆盖 | `approval`（持久化挂起、批准前重新校验计划与权限） |
| 6 | `asyncQueueNode` / 异步队列 | 已覆盖 | `async_queue`（`WAITING_CALLBACK`，一次性回调令牌） |
| 7 | `asyncCallbackNode` / 异步回调 | 已覆盖 | `async_callback`（同异步等待账本） |
| 8 | `gateWay` / 网关节点 | **❌ 拒绝** | 并行网关与任意扇出破坏单活动分支与确定性恢复 |
| 9 | `subProcessNode` / 子流程 | 已覆盖 | `sub_process`（仅已发布版本、最多嵌套 2 层、禁止环、禁止审批/异步/补偿/调试节点） |
| 10 | `dataMergeNode` / 数据合并 | 已覆盖 | `data_merge`（按顺序读取多个来源，有上限，不做并行扇出） |
| 11 | `dataSplitNode` / 数据拆分 | 已覆盖 | `data_split`（有序分块单分支输出） |
| 12 | `jdbcWriteNode` / 数据库表输出 | 已覆盖 | `jdbc_write`（参数化 INSERT，单行/批量上限 500 行） |
| 13 | `uploadByteNode` / 文件上传 | 已覆盖 | `file_upload`（HTTP 上传文本/Base64，不读本地任意路径） |
| 14 | `tableReadNode` / 数据库表输入 | 已覆盖（受控） | `data_query`（经统一数据域 `Queries.run_select` 与业务主体授权） |
| 15 | `downloadByteNode` / 文件下载 | 已覆盖 | `file_download` |
| 16 | `htmlPageNode` / HTML 页面 | **❌ 拒绝** | 不提供 HTML 页面/渲染节点 |
| 17 | `sftpReadNode` / FTP 文件下载 | 已覆盖 | `sftp_read`、`ftp_read`（大小上限与路径穿越校验） |
| 18 | `sftpUploadNode` / FTP 文件上传 | 已覆盖 | `sftp_write`、`ftp_write`（临时文件 + 重命名） |
| 19 | `sharedVariableNode` / 共享变量 | **❌ 拒绝** | 不提供跨执行全局共享可变变量；使用执行内 `variable_set` |
| 20 | `mockResponseNode` / 模拟数据 | 已覆盖（仅草稿） | `mock_response`（`debugOnly`，发布校验拒绝） |
| 21 | `dataMapNode` / 字段名映射 | 已覆盖 | `mapping` |
| 22 | `responseCropNode` / 结果数据裁剪 | 已覆盖 | `response_crop` |
| 23 | `dataTransformNode` / 数据清洗规则 | 已覆盖 | `data_transform`（trim / round / rename / remove / mask 等声明式规则） |
| 24 | `xml2jsonNode` / XML 转 JSON | 已覆盖 | `xml_json`（mode=`xml_to_json`） |
| 25 | `json2xmlNode` / JSON 转 XML | 已覆盖 | `xml_json`（mode=`json_to_xml`） |
| 26 | `dataFilterNode` / 数据过滤器 | 已覆盖 | `data_filter`（受限表达式与条数上限） |
| 27 | `dataValueMapNode` / 字段值转换 | 已覆盖 | `field_value_map` |
| 28 | `mappingTemplateNode` / 高级映射配置 | 已覆盖 | `mapping`（模板/表达式映射）与 `template_render` |
| 29 | `velocityNode` / 格式转换模板 | 已覆盖 | `template_render` |
| 30 | `returnDataNode` / 返回数据 | 已覆盖 | `return_data` |
| 31 | `javaCodeNode` / 执行 Java 脚本 | **❌ 拒绝** | 任意脚本执行不在受治理范围内 |
| 32 | `javaBeanNode` / 调用 JavaBean | **❌ 拒绝** | 不暴露任意 JVM 类/Bean 调用 |
| 33 | `eventNode` / 执行 Java 规则 | **❌ 拒绝** | 不执行外部规则脚本 |
| 34 | `pythonNode` / Python 脚本 | **❌ 拒绝** | 不提供 Python 解释器节点 |
| 35 | `javaScriptCodeNode` / 执行 JS 脚本 | **❌ 拒绝** | 不提供 JS 解释器节点 |
| 36 | `sqlExecuterNode` / 执行 SQL 脚本 | 已覆盖（收窄） | `sql_execute`：仅限参数化写入 DML（INSERT/UPDATE/DELETE），禁止 SELECT/多语句 |
| 37 | `shellNode` / Shell 脚本 | **❌ 拒绝** | 不允许执行 Shell |
| 38 | `kafkaNode` / Kafka 消息 | 已覆盖 | `kafka_send`（acks=all + 幂等生产者） |
| 39 | `jmsWriteNode` / JMS 消息 | 已覆盖 | `jms_send`（JNDI 连接选项在连接 `options` 中配置） |
| 40 | `rabbitMQNode` / RabbitMQ 消息 | 已覆盖 | `rabbitmq_send`（持久化消息与发布确认） |
| 41 | `rocketMQNode` / RocketMQ 消息 | 已覆盖 | `rocketmq_send` |
| 42 | `mqttNode` / MQTT 消息 | 已覆盖 | `mqtt_send`（QoS 0/1/2） |
| 43 | `dingNode` / 钉钉消息 | 已覆盖 | `im_bot`（provider=`dingtalk`） |
| 44 | `dataOutputNode` / 调试日志 | 已覆盖（仅草稿） | `debug_log`（`debugOnly`，发布校验拒绝） |
| 45 | `timeNode` / 定时器 | 已覆盖（收窄） | `delay`（0–30000ms 有界同步等待；不创建分支，预演跳过实际等待） |
| 46 | `variableNode` / 自增量设置 | 已覆盖（执行内） | `variable_set`（op=`increment`） |
| 47 | `weixinNode` / 微信消息 | 已覆盖 | `im_bot`（provider=`wecom`） |
| 48 | `start` / 开始节点 | 已覆盖 | 入口节点 `mcp_action` / `webhook` / `schedule`（单入口约束） |
| 49 | `msgNode` / 发送邮件 | 已覆盖 | `email_send`（SMTP 连接、文本/HTML） |
| 50 | `end` / 结束节点 | 已覆盖 | 隐式结束（画布显示结束胶囊，不落 DSL 节点） |
| 51 | `textNode` / 说明文字 | 已覆盖 | `note` |
| 52 | `ExecNode` / 执行脚本 | **❌ 拒绝** | 参考文件仅此节点带示例代码，不移植任意脚本执行 |

### 拒绝清单

- 并行网关 / 任意扇出：`gateWay`（以及多路由并行分支）。
- 跨执行全局共享可变变量：`sharedVariableNode`（仅保留执行内 `variable_set`）。
- 任意脚本与本地执行：`javaCodeNode`、`javaBeanNode`、`eventNode`、`pythonNode`、`javaScriptCodeNode`、`shellNode`、`ExecNode`。
- HTML 页面：`htmlPageNode`。

## 3. 已实现节点目录（49 项）

按目录分类（`NodeCatalog` 权威定义）：

- **trigger（3）**：`mcp_action`、`webhook`、`schedule`
- **connector（23）**：`http`、`soap`、`im_bot`、`email_send`、`postgres`、`mysql`、`doris`、`jdbc_write`、`sql_execute`、`data_query`、`tcp`、`sftp_read`、`sftp_write`、`ftp_read`、`ftp_write`、`file_download`、`file_upload`、`kafka_send`、`rabbitmq_send`、`rocketmq_send`、`mqtt_send`、`jms_send`、`dubbo`
- **transform（16）**：`mapping`、`field_value_map`、`data_filter`、`data_transform`、`template_render`、`response_crop`、`return_data`、`data_merge`、`data_split`、`variable_set`、`schema_validate`、`xml_json`、`script`、`note`、`mock_response`（草稿专用）、`debug_log`（草稿专用）
- **control（6）**：`switch`、`approval`、`async_queue`、`async_callback`、`delay`、`sub_process`
- **reliability（1）**：`compensate`

补充约束：

- `postgres` / `mysql` / `doris` 动作节点与 `sql_execute` 仅接受写入 DML，静态 SQL 含 `SELECT` / `WITH` / `SHOW` 或模板/分号会以 `READ_SQL_FORBIDDEN` 拒绝。
- `data_query` 拒绝静态 SQL 模板与分号，仅接受统一数据域 `QueryPlan` 可接受的单表查询；执行时以当前业务主体的数据授权、行级区域隔离与来源回执运行，控制台管理员无业务主体权限。
- `jdbc_write` 校验表名/列名标识符，支持单行 `columns` 或批量 `rows`（最多 500 行），每个语句校验 `expectedRows`，整体事务提交/回滚。
- `variable_set` 仅本次执行可见，随节点输出记录并在审批恢复/异步回调恢复时重建，不存在全局共享变量。
- `sub_process` 仅允许调用已发布子流程，发布/计划摘要锁定子流程当前 revision；子流程重新发布会触发父流程 `PLAN_CHANGED`。禁止自调用/环，嵌套深度上限 2，子流程不得包含 `approval`、`async_queue`、`async_callback`、`compensate` 或 `debugOnly` 节点；其效果与连接快照纳入父流程计划。
- `mock_response` / `debug_log` 仅在草稿与预演中可用，发布校验返回 `DEBUG_NODE_NOT_PUBLISHABLE`。
- `delay` 仅允许 0–30000ms；`FlowPolicy` 校验越界返回 `BAD_DELAY`，预演不实际等待。

### 异步等待与回调

- `async_queue` / `async_callback` 正式执行时写入 `async_waits`（仅保存令牌 SHA-256 摘要、执行与节点、状态与过期时间），执行状态为 `WAITING_CALLBACK`；运行回执一次性返回令牌、回调路径与过期时间。
- 回调入口 `POST /api/action/callbacks/{token}` 豁免控制台会话校验，但要求匹配一次性令牌、未过期且执行处于 `WAITING_CALLBACK`；使用条件更新抢占，重复使用返回 `CALLBACK_USED`、过期返回 `CALLBACK_EXPIRED`、伪造/不存在返回 `CALLBACK_NOT_FOUND`。
- 恢复前重新校验 plan revision、幂等/操作号与主体权限，及来源凭证；恢复后继续执行后继节点并保存回调载荷为等待节点输出。
- 启动恢复：中断的 `PROCESSING` 异步等待标记为 `FAILED`；执行已不在 `WAITING_CALLBACK` 的 `PENDING` 等待标记为 `CANCELLED`，不自动重发。

### 连接类型与高级选项

`ConnectionService` 接受连接类型：`http`、`webhook`、`soap`、`im_bot`、`data_mcp`、`postgres`、`mysql`、`doris`、`oracle`、`mssql`、`sap_rfc`、`smtp`、`tcp`、`sftp`、`ftp`、`kafka`、`rabbitmq`、`rocketmq`、`mqtt`、`jms`、`dubbo`。连接 `options` 以非明文方式随加密连接配置保存，用于协议选项（例如 SFTP 主机密钥校验、Kafka 安全参数、JMS `jndi.*` 与 `connectionFactory`）。未包含驱动或插件的连接仍可在草稿保留，但对应节点发布校验会拒绝。

## 4. 连接器插件 SPI（Dubbo 等）

`dubbo` 节点默认不可用，需要安装实现 `cc.provid.mcp.action.core.ConnectorPlugin` 的受信任插件：

```java
public final class DubboConnectorPlugin implements ConnectorPlugin {
    @Override public String nodeKind() { return "dubbo"; }
    @Override public boolean available() { return true; }
    @Override public Map<String, Object> invoke(PluginContext context) throws Exception {
        // context.connectionKind() / endpoint() / connectionConfig()（已解密，仅在当前调用可见）
        // context.nodeConfig()（interfaceName / method / argumentTypes / arguments）
        // context.root()（input / steps / vars / last 模板上下文）
        // context.json() 为共享 ObjectMapper
        return Map.of("result", "…");
    }
}
```

- 通过标准 `ServiceLoader` 注册：在插件 JAR 中提供 `META-INF/services/cc.provid.mcp.action.core.ConnectorPlugin`，内容为实现类全限定名。
- `ConnectorPluginRegistry` 在启动时加载插件；`available()` 返回 `false` 或抛出 `LinkageError` 的插件视为未安装。`GET /api/action/node-catalog` 返回 `requiresPlugin=true` 与 `available=false`；控制台节点库显示为不可拖拽并标记「需插件」。
- 发布校验对需要插件但不可用的节点返回 `CONNECTOR_PLUGIN_REQUIRED`；运行时同样拒绝调用。安装插件后无需新增核心协议依赖或改动引擎。
- **安全边界**：插件与宿主在同一 JVM 进程内以完整权限运行，仅应安装受信任并经过审计的插件；插件必须自行校验输入、限制外部调用超时与返回体积、不得记录或泄漏 `connectionConfig` 中的凭据。宿主的 Dry-Run 会跳过插件执行，正式执行前的幂等/审批/副作用账本由宿主统一管理；插件调用异常会使节点失败，已记录 `STARTED` 的外部效果会进入 `RECONCILE` 待人核对。插件不得绕过宿主直接修改状态库。

## 5. 控制台节点库与拖拽交互

- 流程编辑器加载 `GET /api/action/node-catalog`，以服务端目录生成分组节点库并默认展开，分组可折叠：
  - 默认展开：入口触发（3）、常用连接与写入（9）、常用转换与控制（5），共 17 个常用节点；
  - 位于「更多节点」分隔线下方并默认收起：更多转换（11）、文件传输（6）、消息队列（5）、外部协议与扩展（3）、异步与延时（3）、调试与说明（3）、可靠性（1），共 32 个节点；分组标题显示节点数量，点击展开/收起。
  - 未在分组清单中的未来目录节点自动归入默认收起的「其他节点」分组，保证目录驱动不丢节点。
- **仅支持拖拽添加**：节点库项不再响应点击添加；从节点库拖动到画布空白处，按落点居中创建节点并选中打开配置面板。
- **拖到已有连线插入**：释放点靠近可拆分的普通连线（阈值约 32 flow px）时，原连线被移除，节点居中落在释放点，自动生成 `上游 → 新节点` 与 `新节点 → 下游` 两条连线；原连线标签保留在 `上游 → 新节点` 边上（适用于 `switch` 分支标签保持）。
- 异常/失败/补偿标签的连线与指向 `compensate` 的连线不拆线；`compensate` 与入口节点也可拖到画布但不会插入连线。插入成功后提示「已插入连线并连接两端」。
- 节点配置面板展示目录标题、说明、分类与 `debugOnly` / 插件状态徽标，依据 `configSchema` 提供字符串/数字/布尔快捷字段，并保留 JSON 配置编辑器与原有连线标签/处理方式。`icon` 与 `kindLabel` 只存在于画布视图数据，不写入流程 DSL。
- `mock_response` / `debug_log` 在节点库标记「草稿」，允许草稿预演但发布校验拒绝；缺少插件的 `dubbo` 节点不可拖拽并显示「需插件」。
- 运行面板展示 `WAITING_CALLBACK` 状态、回调路径、一次性令牌与过期时间；执行记录页支持「待回调」筛选与提示。
- 配置面板含「连线」页：选中连线后编辑/清空标签、switch 快捷分支按钮、补偿边连接非补偿节点警告与删除连线。
- 编排文档支持撤销/重做（工具栏与快捷键、连续输入合并、拖动落栈、节点/连线删除原子恢复、source 配置、保存基线脏状态），交互设计见 [EDITOR-HISTORY.md](EDITOR-HISTORY.md)。

## 6. 验证

- 自动化测试 35 项通过：
  - `NodeEngineTest`（5）：声明式转换/变量/过滤/合并/拆分/模板/裁剪执行、草稿节点运行、审批恢复重建变量、目录与拒绝策略、SQL/查询/表名/异步超时校验、`delay` 有界等待与预演跳过。
  - `NodeFeatureIntegrationTest`（5）：节点目录与插件/草稿/未知节点发布护栏；异步回调持久化、一次性恢复与重放/伪造拒绝；子流程发布、环/审批子流程拒绝与版本摘要变更 `PLAN_CHANGED`；TCP 回显与 HTTP 文件上传/下载；SQLite 夹具上的 `jdbc_write`、`sql_execute` 与批量写入。
  - 既有平台/数据域/动作/方言测试共 25 项继续通过（`UnifiedIntegrationTest` 4、`DataDomainIntegrationTest` 4、`FlowEngineTest` 4、`SeriesPolicyTest` 2、`DorisDialectTest` 3、`MysqlDialectTest` 3、`ExprEvaluatorTest` 3、`SqlCommandTest` 2）。
- 前端 `pnpm --dir web build`（`tsc --noEmit` + Vite 构建）通过。
- 本机 JAR 运行时与无头 Chromium 回归见 [ACCEPTANCE.md](ACCEPTANCE.md)。

## 7. 未验证边界

- 真实 Kafka / RabbitMQ / RocketMQ / MQTT / JMS / SMTP / SFTP / FTP 服务端与真实 JDBC 数据库未在本机联调：节点实现通过编译、策略与模拟/本地夹具测试验证，外部协议依赖以连接超时与失败返回保护。
- Dubbo 通过插件 SPI 接入，默认构建未包含 Dubbo 客户端；未安装真实 Dubbo 插件进行实机泛化调用。
- 未执行 Docker 镜像构建（本机 Docker daemon 未启动）。
