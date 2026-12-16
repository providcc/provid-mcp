# 示例与手工验收片段

以下命令假定服务已在 `http://localhost:8080` 启动，管理员密码已保存到 `ADMIN_PASSWORD` 环境变量。使用 `curl` 与 `python3` 即可完成一个最小闭环。示例只写入隔离测试库。

## 1. 登录并创建业务主体

```sh
curl -sS -c /tmp/provid-cookie -H 'Content-Type: application/json' \
  -d "{\"username\":\"admin\",\"password\":\"$ADMIN_PASSWORD\"}" \
  http://localhost:8080/api/auth/login

curl -sS -b /tmp/provid-cookie -H 'Content-Type: application/json' \
  -d '{"name":"demo-operator","description":"合成演示主体"}' \
  http://localhost:8080/api/subjects
```

## 2. 创建一个高风险人工审批流程

```sh
FLOW=$(curl -sS -b /tmp/provid-cookie -H 'Content-Type: application/json' \
  -d '{"name":"订单复核写入","template":"action-write","riskTier":"high_risk"}' \
  http://localhost:8080/api/action/flows | python3 -c 'import sys,json;print(json.load(sys.stdin)["id"])')

curl -sS -b /tmp/provid-cookie -X PUT -H 'Content-Type: application/json' \
  -d '{"status":"PUBLISHED"}' \
  "http://localhost:8080/api/action/flows/$FLOW"
```

## 3. 授予主体流程权限并签发密钥

```sh
curl -sS -b /tmp/provid-cookie -X PUT -H 'Content-Type: application/json' \
  -d "{\"flows\":[{\"flowId\":\"$FLOW\",\"preview\":true,\"execute\":true}],\"templates\":[]}" \
  http://localhost:8080/api/subjects/demo-operator

curl -sS -b /tmp/provid-cookie -H 'Content-Type: application/json' \
  -d '{"name":"demo key","subject":"demo-operator","scopes":["mcp:read","mcp:sql","mcp:write"]}' \
  http://localhost:8080/api/keys
```

保存返回的 `key`（只显示一次），后续以 `Authorization: Bearer <key>` 调用 `/mcp`。

## 4. 通过 MCP 发现工具并预演动作

```sh
curl -sS -H "Authorization: Bearer $MCP_KEY" -H 'Content-Type: application/json' \
  -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"list_actions","arguments":{}}}' \
  http://localhost:8080/mcp
```

实际工具名与输入 Schema 由 `list_actions` 与 `get_action_schema` 返回。动作正式提交需要稳定 `idempotencyKey`；高风险流程返回 `WAITING_APPROVAL` 后，在控制台「审批中心」批准并继续。

## 5. 数据查询最小配置

在控制台配置一个合成 PostgreSQL 数据源（如 `pg`）、受限只读数仓主体（如 `east_reader`，区域 `east`）、发布数据集 `demo.orders`（字段包含 `region, order_id, amount`，主键 `order_id`，批次字段 `batch_id`），再在「访问策略」将业务主体绑定到 `demo.orders`。随后通过 MCP 调用：

```json
{
  "name": "run_select",
  "arguments": {
    "serviceId": "pg",
    "db": "demo",
    "sql": "SELECT order_id, region, amount FROM demo.orders"
  }
}
```

满足完整单行且带数据版本时，响应会包含 `sourceRequestId`，可在关联了 `dataSource` 的动作流程预演与提交时作为 `input.sourceRequestId` 传入。

## 6. 重置演示环境

停止服务，删除 `data/provid-mcp.db*` 后重新以相同主密钥启动即可得到空的控制面；不要删除包含真实业务状态的状态库。
