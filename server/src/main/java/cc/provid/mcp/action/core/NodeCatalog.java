package cc.provid.mcp.action.core;

import cc.provid.mcp.platform.Problem;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Node catalog covering the non-rejected capabilities from the reference ESB catalog,
 * expressed in Provid MCP's governed, deterministic execution model.
 */
public final class NodeCatalog {
    private NodeCatalog() {}

    public static final List<String> CATEGORIES = List.of("trigger", "connector", "transform", "control", "reliability");

    private static final Map<String, NodeSpec> BY_KIND = new LinkedHashMap<>();
    private static final List<NodeSpec> ALL = new ArrayList<>();

    private static Map<String, Object> prop(String type, String title, String description) {
        var m = new LinkedHashMap<String, Object>();
        m.put("type", type);
        m.put("title", title);
        m.put("description", description);
        return m;
    }

    private static Map<String, Object> schema(Object... pairs) {
        var props = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) props.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("type", "object");
        out.put("properties", props);
        return out;
    }

    private static Map<String, Object> map(Object... pairs) {
        var out = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < pairs.length; i += 2) out.put(String.valueOf(pairs[i]), pairs[i + 1]);
        return out;
    }

    private static NodeSpec add(String kind, String title, String description, String category, String icon,
                                String effect, boolean external, boolean connectionRequired, boolean debugOnly,
                                boolean requiresPlugin, Map<String, Object> defaultConfig,
                                Map<String, Object> configSchema, List<String> hints) {
        NodeSpec spec = new NodeSpec(kind, title, description, category, icon, effect, external,
                connectionRequired, debugOnly, requiresPlugin, defaultConfig, configSchema,
                hints == null ? List.of() : List.copyOf(hints));
        ALL.add(spec);
        BY_KIND.put(kind, spec);
        return spec;
    }

    static {
        /* ---------------- trigger ---------------- */
        add("mcp_action", "MCP 入口", "接收来自 MCP 客户端的结构化输入，是 MCP 动作的主入口。",
                "trigger", "plug", "none", false, false, false, false,
                map("toolName", "", "idempotencyKeyExpr", "input.requestId",
                        "inputSchema", map("type", "object", "properties", map(), "required", List.of())),
                schema("toolName", prop("string", "工具名", "snake_case 工具名，发布时全局唯一"),
                        "idempotencyKeyExpr", prop("string", "默认幂等键表达式", "例如 input.requestId"),
                        "inputSchema", prop("object", "输入 Schema", "JSON Schema 定义 MCP 输入契约")),
                List.of("发布时检查 inputSchema 与工具名唯一性；高风险写路径必须经过审批节点。"));
        add("webhook", "Webhook 入口", "可作为入口预留的 Webhook 触发节点。", "trigger", "webhook",
                "none", false, false, false, false, map(),
                schema("inputSchema", prop("object", "输入 Schema", "可选")), null);
        add("schedule", "定时调度", "按 Cron 周期启动流程，平台内按北京时间/配置时区解释。", "trigger", "clock",
                "none", false, false, false, false, map("cron", "0 2 * * *", "timezone", "Asia/Shanghai"),
                schema("cron", prop("string", "Cron 表达式", "例如 0 2 * * *"),
                        "timezone", prop("string", "时区", "例如 Asia/Shanghai")), null);

        /* ---------------- connector ---------------- */
        add("http", "HTTP / REST 接口", "调用 RESTful API；支持连接或静态地址、模板请求体与响应路径提取。",
                "connector", "globe", "write", true, false, false, false,
                map("method", "POST", "path", "/v1/records", "headers", map(), "query", map(),
                        "bodyJson", map(), "responsePath", ""),
                schema("connectionId", prop("string", "连接", "HTTP/Webhook 连接 ID；也可填写静态 URL"),
                        "url", prop("string", "静态 URL", "http:// 或 https:// 地址"),
                        "method", prop("string", "方法", "POST / PUT / PATCH / GET / DELETE"),
                        "path", prop("string", "路径", "相对连接根地址的路径，支持模板"),
                        "headers", prop("object", "请求头", "值支持 {{...}} 模板"),
                        "query", prop("object", "查询参数", "键值支持模板"),
                        "bodyJson", prop("object", "请求体 JSON", "值支持 {{...}} 模板"),
                        "responsePath", prop("string", "响应数据路径", "可选：从响应 JSON 读取路径作为 data")),
                List.of("HTTP 2xx 才视为确认；HTTP 202 返回 DOWNSTREAM_PENDING 进入待核对，不会误报成功。",
                        "成功响应若 success=false 或 ok=false 会以 DOWNSTREAM_REJECTED 拒绝。"));
        add("soap", "SOAP / WebService", "调用 SOAP 服务，默认生成 SOAP Envelope 或使用模板。",
                "connector", "file-code", "write", true, true, false, false,
                map("operation", "invoke", "envelopeTemplate", ""),
                schema("connectionId", prop("string", "SOAP 连接", "soap 类型连接"),
                        "operation", prop("string", "操作名", "SOAP 方法/操作名"),
                        "envelopeTemplate", prop("string", "Envelope 模板", "可选完整 SOAP 模板，支持模板变量")),
                List.of("SOAP 调用默认按写操作分类，命中高风险流程时需人工审批。"));
        add("im_bot", "消息通知", "发送钉钉、企业微信、飞书群机器人或通用 Webhook 通知。",
                "connector", "bell", "notify", true, false, false, false,
                map("provider", "feishu", "message", "操作通知：{{input.requestId}}"),
                schema("provider", prop("string", "通道", "feishu / dingtalk / wecom / generic"),
                        "connectionId", prop("string", "通知连接", "im_bot / http / webhook 连接"),
                        "url", prop("string", "静态地址", "可替代连接地址的机器人 Webhook"),
                        "message", prop("string", "消息模板", "支持 {{...}} 模板")),
                List.of("provider 默认 feishu；钉钉/企业微信使用 msgtype=text 格式，飞书使用 msg_type=text。"));
        add("email_send", "发送邮件", "通过 SMTP 连接发送文本或 HTML 邮件。",
                "connector", "mail", "notify", true, true, false, false,
                map("to", "", "subject", "业务通知", "body", "{{last}}", "html", false),
                schema("connectionId", prop("string", "SMTP 连接", "smtp 类型连接"),
                        "to", prop("string", "收件人", "逗号分隔或数组，支持模板"),
                        "subject", prop("string", "主题", "支持模板"),
                        "body", prop("string", "正文", "支持模板"),
                        "html", prop("boolean", "HTML 正文", "true 时按 text/html 发送")),
                List.of("SMTP 凭据保存在连接中并加密；发送失败不会自动重试，避免重复通知。"));
        for (String db : List.of("postgres", "mysql", "doris")) {
            String title = switch (db) {
                case "postgres" -> "PostgreSQL 写入";
                case "mysql" -> "MySQL / MariaDB 写入";
                default -> "Apache Doris 写入";
            };
            add(db, title, "通过固定 SQL 模板与参数绑定执行受控写入（INSERT/UPDATE/DELETE），默认校验影响行数。",
                    "connector", db.equals("doris") ? "hard-drive" : "database", "write", true, true, false, false,
                    map("sql", "UPDATE demo_table SET status = {{input.status}} WHERE id = {{input.id}}", "expectedRows", 1),
                    schema("connectionId", prop("string", "数据库连接", "postgres / mysql / doris 连接"),
                            "sql", prop("string", "写入 SQL 模板", "只允许写入 DML，使用 {{input.x}} 绑定参数"),
                            "expectedRows", prop("integer", "期望影响行数", "默认 1，不符合时事务回滚")),
                    List.of("动作域禁止使用该节点执行 SELECT；查询请使用受控数据查询节点，继承统一数据授权与来源回执。"));
        }
        add("jdbc_write", "数据库表写入", "按表名与列映射构造参数化 INSERT，支持单行或批量多行写入。",
                "connector", "database", "write", true, true, false, false,
                map("table", "", "columns", map(), "rows", List.of(), "expectedRows", 1),
                schema("connectionId", prop("string", "数据库连接", "postgres / mysql / doris 连接"),
                        "table", prop("string", "目标表", "表名，仅允许字母数字下划线"),
                        "columns", prop("object", "列与值映射", "单行写入：列名 -> 模板值"),
                        "rows", prop("array", "批量行", "列名 -> 值对象数组；与 columns 对象二选一"),
                        "expectedRows", prop("integer", "每行期望影响数", "默认 1")),
                List.of("表名与列名严格校验，不拼接任意标识符；批量写入最多 500 行，整体事务提交/回滚。"));
        add("sql_execute", "执行写入 SQL", "执行参数化写入 SQL（仅 INSERT/UPDATE/DELETE），禁止任意读取与多语句。",
                "connector", "braces", "write", true, true, false, false,
                map("sql", "UPDATE demo_table SET status = {{input.status}} WHERE id = {{input.id}}", "expectedRows", 1),
                schema("connectionId", prop("string", "数据库连接", "postgres / mysql / doris 连接"),
                        "sql", prop("string", "SQL 模板", "仅写入 DML，参数使用 {{input.x}} 绑定"),
                        "expectedRows", prop("integer", "期望影响行数", "默认 1")),
                List.of("SELECT 查询一律拒绝，使用受控数据查询节点；多语句/无效模板同样拒绝。"));
        add("data_query", "受控数据查询", "以当前业务主体验证数据授权、行级隔离与查询计划后执行受控查询，结果进入执行追踪。",
                "connector", "search", "read", false, false, false, false,
                map("serviceId", "", "db", "", "sql", "SELECT order_id, region, amount FROM demo.orders"),
                schema("serviceId", prop("string", "数据源", "Data 域登记的数据源服务标识"),
                        "db", prop("string", "逻辑库", "命名空间，例如 demo"),
                        "sql", prop("string", "受控查询 SQL", "仅支持数据域 run_select 接受的单表 SELECT，不支持模板占位")),
                List.of("只允许静态 SQL，不接受 {{...}} 拼接；按当前业务主体的数据授权与区域隔离重新校验。",
                        "控制台管理员没有数据主体权限，关联此类节点的流程请使用业务主体密钥调用。"));
        add("tcp", "TCP/IP 消息", "通过 TCP Socket 发送文本/JSON 消息，可选读取响应。",
                "connector", "cable", "write", true, true, false, false,
                map("payload", "{{last}}", "expectResponse", true, "timeoutMs", 3000, "maxResponseBytes", 65536),
                schema("connectionId", prop("string", "TCP 连接", "tcp://host:port"),
                        "payload", prop("string", "发送内容", "支持模板，UTF-8 编码"),
                        "expectResponse", prop("boolean", "等待响应", "读取直到对端关闭或达到超时"),
                        "timeoutMs", prop("integer", "超时毫秒", "500–20000"),
                        "maxResponseBytes", prop("integer", "最大响应字节", "最多 1 MiB")),
                List.of("单次发送/读取有上限，超时或连接失败不会自动重试，避免重复投递。"));
        add("sftp_read", "SFTP 文件下载", "从已配置 SFTP 连接读取文件内容（Base64，受大小限制）。",
                "connector", "download", "read", true, true, false, false,
                map("path", "/inbound/data.csv", "maxBytes", 1048576),
                schema("connectionId", prop("string", "SFTP 连接", "sftp 类型连接"),
                        "path", prop("string", "远程路径", "相对或绝对路径，禁止 .."),
                        "maxBytes", prop("integer", "最大字节数", "默认 1 MiB，上限 10 MiB")),
                List.of("主机密钥校验可通过连接 options.strictHostKeyChecking 启用；默认遵循 JSch 行为。"));
        add("sftp_write", "SFTP 文件上传", "将模板或 Base64 内容写入 SFTP 文件。",
                "connector", "upload", "write", true, true, false, false,
                map("path", "/outbound/result.json", "content", "{{last}}", "contentBase64", "", "encoding", "text"),
                schema("connectionId", prop("string", "SFTP 连接", "sftp 类型连接"),
                        "path", prop("string", "远程路径", "禁止 .. 路径穿越"),
                        "content", prop("string", "文本内容", "encoding=text 时使用，支持模板"),
                        "contentBase64", prop("string", "Base64 内容", "与 content 二选一，优先 Base64"),
                        "encoding", prop("string", "编码", "text / base64")),
                List.of("写入先写临时文件再重命名，单文件上限 10 MiB；失败不重试。"));
        add("ftp_read", "FTP 文件下载", "从已配置 FTP 连接下载文件（Base64，受大小限制）。",
                "connector", "download", "read", true, true, false, false,
                map("path", "/inbound/data.csv", "maxBytes", 1048576),
                schema("connectionId", prop("string", "FTP 连接", "ftp://user@host:21/path"),
                        "path", prop("string", "远程路径", "禁止 .."),
                        "maxBytes", prop("integer", "最大字节数", "默认 1 MiB，上限 10 MiB")),
                null);
        add("ftp_write", "FTP 文件上传", "将模板或 Base64 内容上传到 FTP。",
                "connector", "upload", "write", true, true, false, false,
                map("path", "/outbound/result.json", "content", "{{last}}", "contentBase64", "", "encoding", "text"),
                schema("connectionId", prop("string", "FTP 连接", "ftp 类型连接"),
                        "path", prop("string", "远程路径", "禁止 .."),
                        "content", prop("string", "文本内容", "encoding=text 时使用，支持模板"),
                        "contentBase64", prop("string", "Base64 内容", "与 content 二选一"),
                        "encoding", prop("string", "编码", "text / base64")),
                null);
        add("file_download", "文件下载", "通过 HTTP 连接或静态地址下载文件（Base64，受大小限制）。",
                "connector", "cloud-download", "read", true, false, false, false,
                map("path", "", "maxBytes", 1048576),
                schema("connectionId", prop("string", "HTTP 连接", "HTTP/Webhook 连接"),
                        "url", prop("string", "静态 URL", "可替代连接"),
                        "path", prop("string", "路径", "相对连接根地址"),
                        "maxBytes", prop("integer", "最大字节数", "默认 1 MiB，上限 5 MiB")),
                null);
        add("file_upload", "文件上传", "通过 HTTP PUT/POST 上传文本或 Base64 文件内容。",
                "connector", "cloud-upload", "write", true, false, false, false,
                map("method", "PUT", "path", "/files/upload", "content", "{{last}}", "contentBase64", "",
                        "encoding", "text", "contentType", "application/octet-stream"),
                schema("connectionId", prop("string", "HTTP 连接", "HTTP/Webhook 连接"),
                        "url", prop("string", "静态 URL", "可替代连接"),
                        "method", prop("string", "方法", "PUT / POST / PATCH"),
                        "path", prop("string", "路径", "相对连接根地址"),
                        "content", prop("string", "文本内容", "encoding=text 时使用，支持模板"),
                        "contentBase64", prop("string", "Base64 内容", "与 content 二选一"),
                        "contentType", prop("string", "Content-Type", "上传内容类型")),
                List.of("上传/下载大小有上限；不读取任意本地文件路径，内容只来自模板或 Base64 输入。"));
        add("kafka_send", "Kafka 消息", "向 Kafka Topic 发送消息（幂等生产者，acks=all）。",
                "connector", "send", "write", true, true, false, false,
                map("topic", "", "key", "", "payload", "{{last}}"),
                schema("connectionId", prop("string", "Kafka 连接", "kafka://broker:9092"),
                        "topic", prop("string", "Topic", "目标 Topic"),
                        "key", prop("string", "消息 Key", "可选，支持模板"),
                        "payload", prop("string", "消息内容", "支持模板")),
                List.of("使用 acks=all + 幂等生产者；未确认响应会抛出异常，不会自动重试业务消息。"));
        add("rabbitmq_send", "RabbitMQ 消息", "向 RabbitMQ exchange/routing key 发布持久化消息并等待 Broker 确认。",
                "connector", "send", "write", true, true, false, false,
                map("exchange", "", "routingKey", "", "payload", "{{last}}"),
                schema("connectionId", prop("string", "RabbitMQ 连接", "rabbitmq://user@host:5672/vhost"),
                        "exchange", prop("string", "Exchange", "留空使用默认 exchange"),
                        "routingKey", prop("string", "Routing Key", "路由键/队列名"),
                        "payload", prop("string", "消息内容", "支持模板")),
                null);
        add("rocketmq_send", "RocketMQ 消息", "向 RocketMQ Topic 发送消息并等待 SendResult。",
                "connector", "send", "write", true, true, false, false,
                map("topic", "", "tag", "", "key", "", "payload", "{{last}}"),
                schema("connectionId", prop("string", "RocketMQ 连接", "rocketmq://namesrv:9876"),
                        "topic", prop("string", "Topic", "目标 Topic"),
                        "tag", prop("string", "Tag", "可选 Tag"),
                        "key", prop("string", "消息 Key", "可选"),
                        "payload", prop("string", "消息内容", "支持模板")),
                null);
        add("mqtt_send", "MQTT 消息", "向 MQTT Broker 发布 QoS 消息并等待发布完成。",
                "connector", "send", "write", true, true, false, false,
                map("topic", "", "qos", 1, "payload", "{{last}}"),
                schema("connectionId", prop("string", "MQTT 连接", "mqtt://host:1883"),
                        "topic", prop("string", "Topic", "发布主题"),
                        "qos", prop("integer", "QoS", "0 / 1 / 2"),
                        "payload", prop("string", "消息内容", "支持模板")),
                null);
        add("jms_send", "JMS 消息", "通过 JMS 连接（JNDI/连接配置）发送队列或主题消息。",
                "connector", "send", "write", true, true, false, false,
                map("destination", "", "destinationType", "queue", "payload", "{{last}}"),
                schema("connectionId", prop("string", "JMS 连接", "jms://host:port"),
                        "destination", prop("string", "目标名称", "队列或主题 JNDI 名"),
                        "destinationType", prop("string", "目标类型", "queue / topic"),
                        "payload", prop("string", "消息内容", "支持模板")),
                List.of("JMS 依赖外部 JMS 提供者；连接 options 中可配置 jndi.* 与 connectionFactory。"));
        add("dubbo", "Dubbo 调用（插件）", "通过连接器插件执行 Dubbo RPC 泛化调用；默认构建不包含 Dubbo 客户端。",
                "connector", "network", "write", true, true, false, true,
                map("interfaceName", "", "method", "", "argumentTypes", List.of(), "arguments", List.of()),
                schema("connectionId", prop("string", "Dubbo 连接", "dubbo://registry-or-host:port"),
                        "interfaceName", prop("string", "接口", "全限定接口名"),
                        "method", prop("string", "方法", "方法名"),
                        "argumentTypes", prop("array", "参数类型", "Java 类型名数组"),
                        "arguments", prop("array", "参数值", "参数数组，支持模板")),
                List.of("需安装实现 ConnectorPlugin 的 Dubbo 插件；未安装时发布校验直接拒绝。"));

        /* ---------------- transform & control ---------------- */
        add("mapping", "字段映射模板", "将输入字段/表达式映射为目标 JSON 结构。", "transform", "waypoints",
                "none", false, false, false, false,
                map("mappings", map()),
                schema("mappings", prop("object", "字段映射", "目标字段 -> {{input.x}} 模板或表达式"),
                        "expression", prop("string", "表达式", "可选单表达式输出 result")),
                null);
        add("field_value_map", "字段值转换", "按字段值字典转换枚举/编码值，未命中时保留原值。", "transform", "shuffle",
                "none", false, false, false, false,
                map("source", "input", "mappings", map(), "keepUnmapped", true),
                schema("source", prop("string", "来源路径", "例如 input、last 或 steps.x.output"),
                        "mappings", prop("object", "字段值映射", "字段 -> {原值: 新值}"),
                        "keepUnmapped", prop("boolean", "保留未匹配值", "默认 true")),
                null);
        add("data_filter", "数据过滤器", "用受限表达式筛选数组元素，限制最大处理条数。", "transform", "filter",
                "none", false, false, false, false,
                map("source", "input.items", "condition", "true", "maxItems", 1000),
                schema("source", prop("string", "来源路径", "指向数组的路径，例如 last.rows"),
                        "condition", prop("string", "过滤表达式", "可使用 item、index、vars、input"),
                        "maxItems", prop("integer", "最大条数", "1–2000")),
                List.of("仅支持受限表达式，不支持脚本；数组超限时截断并在结果中标记 truncated。"));
        add("data_transform", "数据清洗规则", "对对象/数组执行声明式清洗操作（trim、round、rename、mask 等）。",
                "transform", "sparkles", "none", false, false, false, false,
                map("source", "input", "operations", List.of()),
                schema("source", prop("string", "来源路径", "对象或对象数组路径"),
                        "operations", prop("array", "清洗操作列表", "支持 trim/lowercase/uppercase/round/default/rename/remove/mask/replace")),
                null);
        add("template_render", "格式转换模板", "按 {{表达式}} 渲染文本模板，返回 text 与 value。", "transform", "file-text",
                "none", false, false, false, false,
                map("template", "{{input}}"),
                schema("template", prop("string", "模板", "支持 {{input.x}}、{{vars.x}}、{{last}} 等")),
                null);
        add("response_crop", "结果数据裁剪", "对结果对象/数组裁剪字段、限制字符串长度，控制回执体积。", "transform", "scissors",
                "none", false, false, false, false,
                map("source", "last", "include", List.of(), "exclude", List.of(), "maxStringLength", 0),
                schema("source", prop("string", "来源路径", "例如 last 或 steps.x.output"),
                        "include", prop("array", "保留字段", "为空保留全部顶层字段"),
                        "exclude", prop("array", "排除字段", "顶层移除字段"),
                        "maxStringLength", prop("integer", "字符串最大长度", "0 不限制；最大 10000")),
                null);
        add("return_data", "返回数据", "组装最终输出字段（可在映射基础上合并 source 对象）。", "transform", "package",
                "none", false, false, false, false,
                map("fields", map()),
                schema("source", prop("string", "来源路径", "可选，作为基础对象合并"),
                        "fields", prop("object", "返回字段", "字段 -> 模板/表达式")),
                null);
        add("data_merge", "数据合并", "合并多个数组或对象来源（单活动分支内），受条数上限约束。",
                "transform", "merge", "none", false, false, false, false,
                map("sources", List.of(), "mode", "array", "maxItems", 1000),
                schema("sources", prop("array", "来源路径列表", "例如 last.rows、input.itemsA"),
                        "mode", prop("string", "合并模式", "array（连接数组）/ object（合并对象）"),
                        "maxItems", prop("integer", "数组最大条数", "1–2000")),
                List.of("不是并行网关：所有来源按顺序读取并合并，不做并行扇出。"));
        add("data_split", "数据拆分", "将数组按固定大小拆分为有序块（单分支输出，不做并行扇出）。",
                "transform", "split", "none", false, false, false, false,
                map("source", "input.items", "chunkSize", 100, "maxItems", 2000),
                schema("source", prop("string", "数组路径", "指向待拆分数组"),
                        "chunkSize", prop("integer", "每块条数", "1–500"),
                        "maxItems", prop("integer", "最大处理条数", "1–2000")),
                null);
        add("variable_set", "执行内变量", "设置/递增仅本次执行可见的变量，可在后续节点通过 vars.x 引用。",
                "transform", "variable", "none", false, false, false, false,
                map("variables", map()),
                schema("variables", prop("object", "变量定义", "变量名 -> 模板值，或 {op, value} 对象（set/increment/append/merge）")),
                List.of("禁止跨执行共享变量；变量随节点输出记录，审批/异步恢复时自动重放。"));
        add("schema_validate", "输入结构校验", "使用 JSON Schema 校验输入，不满足时终止流程。", "transform", "check-check",
                "none", false, false, false, false,
                map("schema", map("type", "object", "properties", map(), "required", List.of())),
                schema("schema", prop("object", "JSON Schema", "对上游输入进行校验")), null);
        add("xml_json", "XML ↔ JSON", "在 XML 与 JSON 之间转换。", "transform", "braces",
                "none", false, false, false, false,
                map("mode", "json_to_xml", "rootTag", "Envelope"),
                schema("mode", prop("string", "方向", "json_to_xml / xml_to_json"),
                        "rootTag", prop("string", "根标签", "JSON 转 XML 的根节点名"),
                        "xml", prop("string", "XML 文本", "xml_to_json 时可选，留空使用上游输出")),
                null);
        add("script", "受限表达式", "使用无副作用受限表达式求值并输出 result。", "transform", "code",
                "none", false, false, false, false,
                map("expression", "input"),
                schema("expression", prop("string", "表达式", "仅支持安全比较、逻辑与路径读取，不支持脚本")),
                List.of("不是 JavaScript/Python/Shell 执行器，无法执行任意代码。"));
        add("note", "说明文字", "流程内注释节点，原样透传上游输出并记录说明。", "transform", "sticky-note",
                "none", false, false, false, false, map("text", ""),
                schema("text", prop("string", "说明", "给维护者看的注释文字")), null);
        add("mock_response", "模拟数据（草稿专用）", "返回静态模拟响应，仅用于草稿预演，发布时会被拒绝。",
                "transform", "bug", "none", false, false, true, false,
                map("response", map("ok", true)),
                schema("response", prop("object", "模拟响应", "支持模板")),
                List.of("debugOnly：发布校验直接拒绝，防止模拟节点进入生产动作。"));
        add("debug_log", "调试日志（草稿专用）", "记录当前上游/指定值到步骤追踪，发布时会被拒绝。",
                "transform", "terminal", "none", false, false, true, false,
                map("label", "debug", "value", "{{last}}"),
                schema("label", prop("string", "标签", "调试输出标签"),
                        "value", prop("string", "值模板", "默认输出上游值")),
                List.of("debugOnly：仅草稿/预演可执行。"));
        add("switch", "条件路由", "按布尔表达式选择两路互斥分支。", "control", "git-branch",
                "none", false, false, false, false,
                map("expression", "true", "trueLabel", "true", "falseLabel", "false"),
                schema("expression", prop("string", "条件表达式", "例如 input.amount >= 100"),
                        "trueLabel", prop("string", "真分支标签", "与出边 label 一致"),
                        "falseLabel", prop("string", "假分支标签", "与出边 label 一致")), null);
        add("approval", "写操作人工审批", "挂起执行等待人工批准，恢复前重新校验计划、密钥与来源。", "control", "user-check",
                "none", false, false, false, false,
                map("message", "请确认本次写操作", "timeoutSec", 43200),
                schema("message", prop("string", "审批说明", "展示给审批人的说明，支持模板"),
                        "timeoutSec", prop("integer", "超时秒数", "审批保留时限")),
                List.of("高风险流程所有可达写入路径必须经过审批节点。"));
        add("async_queue", "异步队列", "创建持久化等待凭据，将执行挂起为 WAITING_CALLBACK，由队列 Worker/回调恢复。",
                "control", "list-ordered", "none", false, false, false, false,
                map("queue", "default", "timeoutSec", 900),
                schema("queue", prop("string", "队列名称", "用于外部 Worker 路由"),
                        "timeoutSec", prop("integer", "等待超时秒数", "30–86400，默认 900")),
                List.of("等待记录写入 SQLite，重启后仍可通过一次性回调令牌恢复。"));
        add("async_callback", "异步回调等待", "挂起执行并签发一次性限时回调令牌，等待外部系统结果后继续。",
                "control", "play-circle", "none", false, false, false, false,
                map("timeoutSec", 900),
                schema("timeoutSec", prop("integer", "等待超时秒数", "30–86400，默认 900")),
                List.of("回调令牌只展示一次且仅存储摘要；过期、使用过或伪造令牌均被拒绝。"));
        add("delay", "延时等待", "在限定范围内同步等待后继续后继节点，用于退避或节流；最长 30 秒，不跨重启保留。",
                "control", "timer", "none", false, false, false, false,
                map("milliseconds", 1000),
                schema("milliseconds", prop("integer", "等待毫秒", "0–30000；预演跳过实际等待")),
                List.of("单次有界等待，不创建并行分支；执行中断时节点失败且不会自动重试。"));
        add("sub_process", "子流程", "同步调用已发布的子流程版本；禁止自调用/环，嵌套深度受限且子流程不得含审批或异步等待。",
                "control", "workflow", "write", false, false, false, false,
                map("flowId", ""),
                schema("flowId", prop("string", "目标流程 ID", "必须为已发布流程；发布时锁定当前版本摘要")),
                List.of("子流程实际效果与连接配置纳入父流程发布快照；子流程重新发布后父流程计划变化需重新审批。"));

        /* ---------------- reliability ---------------- */
        add("compensate", "失败补偿", "失败/异常边上的实际逆向写入；仅记录备注或无外部副作用的补偿禁止发布。",
                "reliability", "undo", "write", false, false, false, false,
                map("method", "POST", "path", "/v1/compensate", "bodyJson", map(), "note", "补偿失败写入"),
                schema("connectionId", prop("string", "连接", "HTTP 连接或数据库连接"),
                        "method", prop("string", "方法", "POST / PUT / PATCH / DELETE"),
                        "path", prop("string", "路径", "HTTP 相对路径"),
                        "bodyJson", prop("object", "请求体", "HTTP 补偿请求体，支持模板"),
                        "sql", prop("string", "补偿 SQL", "数据库 DML 模板，禁止 SELECT"),
                        "expectedRows", prop("integer", "期望影响行数", "默认 1")),
                List.of("补偿只允许真实逆向操作，且仅在已确认前序写入失败/异常时触发。"));
    }

    public static List<NodeSpec> all() {
        return List.copyOf(ALL);
    }

    public static Optional<NodeSpec> find(String kind) {
        return Optional.ofNullable(kind == null ? null : BY_KIND.get(kind));
    }

    public static NodeSpec require(String kind) {
        return find(kind).orElseThrow(() -> new Problem(422, "CONNECTOR_NOT_IMPLEMENTED",
                "未知或不支持的节点类型: " + kind));
    }

    public static boolean known(String kind) {
        return kind != null && BY_KIND.containsKey(kind);
    }

    public static String effect(String kind) {
        return find(kind).map(NodeSpec::effect).orElse("none");
    }

    public static boolean isEffect(String kind) {
        return List.of("write", "notify").contains(effect(kind));
    }

    public static boolean isExternal(String kind) {
        return find(kind).map(NodeSpec::external).orElse(false);
    }

    public static boolean isDebugOnly(String kind) {
        return find(kind).map(NodeSpec::debugOnly).orElse(false);
    }

    public static boolean requiresPlugin(String kind) {
        return find(kind).map(NodeSpec::requiresPlugin).orElse(false);
    }

    public static boolean connectionRequired(String kind) {
        return find(kind).map(NodeSpec::connectionRequired).orElse(false);
    }
}
