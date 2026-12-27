# WorkNexus API 文档

- 默认应用地址：`http://localhost:8080`（`docker compose` 映射到宿主机 `8081`）。
- 除 SSE 与 WebSocket 外，请求/响应均为 JSON（`Content-Type: application/json`）。
- 所有 HTTP 请求支持 `X-Trace-Id` 请求头：缺失时自动生成，并回写到响应头；流水线、审计等链路会透传该 traceId。
- 统一错误响应体（全局异常处理）：`{"code": "...", "message": "..."}`；审计跨范围登记接口例外，返回 `{"error": "..."}`。

## 1. 导入 ImportController

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/imports` | Body：`workspaceId`(Long)、`operatorId`(Long)、`fileName`(String)、`mime`(String)、`sizeBytes`(Long)、`sourceType`(`UPLOAD_DOC`/`IMPORT_STRUCT`/`DISTRIBUTED_COPY`)、`importMode`(`FULL_PIPELINE`/`CLASSIFY_ONLY`)、`payloadJson`(String，结构化载荷 JSON 字符串；为 `null` 或空白时写入 `{}`)、`traceId`(String，可空)、`fileAssetId`(Long，可空，指向 `/api/files/upload` 已上传对象) | 同一事务写入 `file_asset` -> `document`（仅 `UPLOAD_DOC`）-> `data_record` -> `import_operation`；返回 `{"documentId": Long, "dataRecordId": Long}`（非 `UPLOAD_DOC` 时 `documentId` 为 `null`）。传 `fileAssetId` 时复用该已上传 `file_asset`（不新增行，且要求其 `object_key` 非空，否则 400），`fileName`/`mime`/`sizeBytes` 为空时从该记录回填；不传 `fileAssetId` 时沿用旧行为（新建 `file_asset`，`object_key` 为 `null`） |

### 原文件 FileController（`/api/files`）

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/files/upload` | `multipart/form-data`：`file`(文件，必填)、`workspaceId`(Long，必填)、`uploaderId`(Long，可空) | 校验扩展名、Content-Type、大小上限（`worknexus.storage.max-file-size`）与 workspace 配额后写入对象存储，新增 `file_asset`（含 `object_key`/`bucket`）并写 `FILE_UPLOAD` 审计；返回 `{fileAssetId, objectKey, bucket, sizeBytes, fileName, mime}` |
| GET | `/api/files/{id}/url` | Path：`id`(fileAssetId)；Query：`expiresSeconds`(Integer，可空，默认 300，限制 60-3600)、`userId`(Long，可空，操作人) | 校验 `file_asset` 存在后写 `FILE_URL_READ` 审计（`operator_id` 取 `userId`，可空；`target_type='FILE'`、`target_id=id`、`trace_id` 取当前链路），再返回对象存储预签名下载地址：`{url, expiresSeconds}`；`file_asset` 不存在返回 400 |
| GET | `/api/files/{id}` | Path：`id`(fileAssetId) | 返回文件元数据：`{id, workspaceId, uploaderId, fileName, mime, sizeBytes, objectKey, bucket, createdAt}`；`file_asset` 不存在返回 400 |

字段说明：

- `file`：允许扩展名 `png/jpg/jpeg/gif/webp`、`mp4/mov/webm`、`pdf/doc/docx/xls/xlsx/csv/json/txt/md/zip`，Content-Type 需在白名单内。
- 预签名 URL 的真实下载用途：对 `GET /api/files/{id}/url` 返回的 `url` 直接发起 HTTP GET 即可下载对象原始字节（`scripts/demo.sh` 主线 1 下载后与上传文件逐字节比对）。
- `fileAssetId`：`file_asset.id`，可再传给 `POST /api/imports` 的 `fileAssetId` 复用。
- `objectKey`：对象存储 key，格式 `w/{workspaceId}/{yyyyMM}/{uuid}.{ext}`。
- `bucket`：对象存储桶名（`worknexus.storage.bucket`，默认 `worknexus`）。

## 2. 流水线 Pipeline / ClassifyOnly / SmartClassify

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/pipeline/full` | Body：`dataRecordId`(Long)、`traceId`(String，可空) | 同步执行完整流水线：PARSE -> RECONSTRUCT -> VALIDATE（失败重试，仍失败进入 MANUAL_REVIEW 并写复核队列）-> CLASSIFY -> ARCHIVE -> DONE；返回 `{"taskId": Long}` |
| POST | `/api/pipeline/classify-only` | Body：`dataRecordId`(Long)、`traceId`(String，可空) | 只执行 PARSE -> CLASSIFY -> ARCHIVE；返回 `{"taskId": Long}` |
| POST | `/api/pipeline/classify-smart` | Body：`dataRecordId`(Long)、`traceId`(String，可空) | 三级分类：规则命中 -> 模型兜底 -> 人工确认（写 `review_queue`，`reason=CLASSIFY_UNCERTAIN`）；返回 `{"categoryId": Long\|null, "basisType": "RULE"\|"MODEL"\|null, "confidence": double, "needHuman": boolean}` |
| GET | `/api/pipeline/tasks/{taskId}/progress` | Path：`taskId` | SSE 进度订阅（`text/event-stream`），事件名 `progress`，`data` 为 `{"step": "...", "pct": 0-100}`；流水线同步执行，若订阅时任务已完成可能只保持连接直至客户端超时 |

## 3. 人工复核 ReviewController

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/reviews` | Query：`status`（可空，默认 `PENDING`） | 按 `id` 升序返回复核队列：`[{id, documentId, dataRecordId, reason, status}]` |
| POST | `/api/reviews/{id}/submit` | Body：`humanPayload`(String，JSON 对象字符串)、`correctedCategoryId`(Long，可空)、`ruleExpr`(String，可空；写入 `category.rule_expr`，该列为 JSON 类型需传合法 JSON) | 人工改判：更新复核状态为 `HANDLED`、回写 `data_record.category_id`/置信度 1.0、回流 `eval_dataset`（source=`人工复核回流`）、更新经验库，可选更新类目规则；返回 `{"status": "HANDLED", "evalDatasetId": Long}` |
| POST | `/api/reviews/{id}/approve-agent` | 无 | 采纳 Agent 结果：状态置 `APPROVED`，不写评测集；返回 `{"status": "APPROVED", "evalDatasetId": null}` |

## 4. 评测 EvalController

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/eval/runs` | Body：`promptVersion`(String)、`model`(String)、`holdoutOnly`(boolean) | 从 `eval_dataset` 取样本跑批并写入 `eval_run`；返回 `EvalRun`：`{id, promptVersion, model, datasetSize, fidelity, classifyAccuracy, reviewRate, agentClosureRate, costPerDoc, p95Ms, baselineRunId}`。样本数为 0 返回 400；保真度低于最新基线超过容差 0.02 返回 409 并回滚 |

## 5. 任务书 TaskController

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/tasks/task-templates` | Body：`name`(String)、`itemsJson`(String，JSON 数组字符串)、`deptId`(Long，可空)、`createdBy`(Long，可空) | 创建任务书模板；返回 `{"id": Long}` |
| POST | `/api/tasks/task-books` | Body：`templateId`(Long)、`title`(String)、`periodStart`(String，`yyyy-MM-dd`)、`periodEnd`(String，`yyyy-MM-dd`)、`deptId`(Long，可空)、`creatorId`(Long，可空) | 按模板创建任务书（DRAFT）及任务项；返回 `{"bookId": Long}` |
| POST | `/api/tasks/task-books/{id}/publish` | Path：`id`(bookId)；Body：`mode`(`BY_PERSON`/`BY_POSITION`/`BY_DEPT`)、`targetIds`(Long 数组：按人时为用户 ID，按岗位时为 positionId，按部门时为 deptId) | 发布任务书（仅 DRAFT 可发布）：生成 `task_assignment` 与 `TASK_PUBLISHED` 通知，状态置 `PUBLISHED`；返回 `{"bookId": Long, "status": "PUBLISHED", "targetUserCount": int, "assignmentCount": int, "notificationCount": int}`（注意：响应不含 assignmentId） |
| POST | `/api/tasks/assignments/{id}/receipt` | Path：`id`(assignmentId)；Body：`submitterId`(Long，可空)、`content`(String)、`attachmentsJson`(String，必填 JSON 数组字符串，如 `"[]"`；元素可为数字 `fileAssetId`、对象 `{"fileAssetId": Long}` / `{"id": Long}`，纯字符串视为旧文件名格式忽略) | 提交任务回执：先解析 `attachmentsJson` 中的 `fileAssetId`，逐个校验 `file_asset` 存在且 `object_key` 非空（否则 400），校验通过后写 `FILE_ATTACH` 审计（`operator_id=submitterId`，`target_type='FILE'`），再写 `task_receipt`（`attachments` 原样保存）并更新 `task_assignment.receipt_text/receipt_at`；返回 `{"receiptId": Long}` |
| PUT | `/api/tasks/assignments/{id}/progress` | Path：`id`(assignmentId)；Body：`status`(`TODO`/`DOING`/`DONE`/`BLOCKED`)、`progress`(Integer，0-100) | 更新任务状态与进度；返回 `{"assignmentId": Long, "status": String, "progress": int}` |
| GET | `/api/tasks/task-books/{id}/summary` | Path：`id`(bookId) | 任务书汇总：`{total, doneCount, completionRate, overdueCount, receiptSummary: {assigneeId: [receiptText...]}}` |
| GET | `/api/tasks/task-books/{id}/weekly-report` | Path：`id`(bookId) | 导出 Markdown 周报（`Content-Type: text/markdown;charset=UTF-8`），包含周期、汇总指标与责任人/任务/状态/进度/回执表格 |
| GET | `/api/tasks/{taskId}/snapshots/{step}` | Path：`taskId`(Long)、`step`(String，大小写敏感，如 `PARSE`/`RECONSTRUCT`/`VALIDATE`/`CLASSIFY`/`ARCHIVE`) | 读回该任务指定步骤最新不可变快照：返回 `{"taskId": Long, "step": String, "snapshotKey": String, "content": String}`，`content` 为完整快照 JSON 文本（成功步骤含 `output`，失败步骤含 `error`）；无快照记录或 `snapshot_key` 为空时抛 `IllegalArgumentException`，由全局异常处理返回 HTTP 400 `{"code": "40001", "message": "no snapshot for task {taskId} step {step}"}`（不存在对应快照不返回 404） |

## 6. 会话与通知 ChatController / WebSocket

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/chat/conversations` | 无 | 当前演示用户（固定 `userId=1`）的会话列表：`[{id, type, refId, title, lastMsgAt, unreadCount}]` |
| POST | `/api/chat/conversations` | Body：`type`(String，`TASK`/`DOC`/`REVIEW`/`DIRECT`)、`refId`(Long，可空)、`title`(String) | 创建或加入会话；返回 `{"conversationId": Long}` |
| GET | `/api/chat/conversations/{id}/messages` | Path：`id`；Query：`after`（Long，默认 0） | 增量拉取消息（`id > after`）：`[{id, conversationId, senderId, content, msgType, fileAssetId, createdAt, fileUrl}]`；`msgType=FILE` 且 `fileAssetId` 非空时 `fileUrl` 为 300 秒有效的预签名下载地址，其它类型为 `null` |
| POST | `/api/chat/conversations/{id}/messages` | Path：`id`；Body：`senderId`(Long，可空，默认 1)、`content`(String)、`msgType`(String，可空，`TEXT`/`FILE`/`SYSTEM`)、`fileAssetId`(Long，`msgType=FILE` 时必填) | 发送消息并向订阅者推送；`msgType=FILE` 时校验 `fileAssetId` 对应的 `file_asset` 存在且 `object_key` 非空（缺失、为空或不存在均返回 400），写 `FILE_ATTACH` 审计（`operator_id=senderId`、`target_type='FILE'`），推送 payload 带 `fileUrl`；`msgType=FILE` 返回 `{"messageId": Long, "fileAssetId": Long, "fileUrl": String}`，其它类型返回 `{"messageId": Long}` |
| PUT | `/api/chat/conversations/{id}/read` | Path：`id`；Body：`msgId`(Long) | 推进已读游标；返回 `{"status": "OK"}` |

**业务状态变更自动写入 SYSTEM 消息**

以下三类状态变更会自动以 `msg_type='SYSTEM'`、`sender_id=NULL` 写入对应绑定会话，可通过 `GET /api/chat/conversations/{id}/messages` 查询（`type` 仅允许 `TASK`/`DOC`/`REVIEW`，其它值忽略）：

- 重构完成：`FULL_PIPELINE` 流转到 `DONE` 且写入 `finished_at` 后，向 `TASK` 会话（`ref_id=taskId`）写入「重构完成：任务 {taskId} 已归档，流水线 DONE」；
- 任务发布：任务书发布成功（生成 `task_assignment` 与通知后），向 `TASK` 会话（`ref_id=bookId`）写入「任务发布：任务书 {bookId} 已发布给 {n} 人」；
- 复核结果：人工复核 `submit` / `approve-agent` 完成状态更新与副表写入后，向 `REVIEW` 会话（`ref_id=reviewId`）写入「复核结果：复核单 {reviewId} 已改判为人工结果」或「复核结果：复核单 {reviewId} 已批准 Agent 建议」。

SYSTEM 消息会话标题为 `SYSTEM-{type}-{refId}`，写入失败只记录告警日志，不阻断业务主流程（不影响业务事务提交）。

**WebSocket `/ws/notify`**

- 连接：`ws://localhost:8080/ws/notify`（v1 演示口径不强制认证，允许全部 origin）。
- 客户端发送 JSON 订阅/取消订阅命令：
  - `{"action":"subscribe","topic":"/topic/conversation/{conversationId}"}`
  - `{"action":"unsubscribe","topic":"/topic/conversation/{conversationId}"}`
- 订阅后，会话新消息会以文本帧推送给该连接。

## 7. 文档分享与下发 ShareController / DistributionController

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/documents/{id}/share` | Path：`id`(documentId)；Body：`targetUserId`(Long)、`grantedBy`(Long)、`expiresAt`(String，可空，格式 `yyyy-MM-dd HH:mm:ss`) | 给指定个人授予文档 `READ_ONLY` ACL（写 `document_acl` 与 `SHARE_GRANT` 审计）；返回 `{"aclId": Long}` |
| POST | `/api/documents/{id}/distribute` | Path：`id`(documentId)；Body：`sourceOwnerId`(Long)、`targetUserIds`(Long 数组)、`withCopy`(boolean) | 文档下发：逐目标做组织树 + 角色树方向校验（禁止下级向上级，40303），写 `document_distribution`（PENDING）与通知；返回 `{"ids": [distributionId...]}` |
| POST | `/api/distributions/{id}/accept` | Path：`id`(distributionId)；Body：`userId`(Long，必须为目标接收人) | 接收下发：PENDING -> ACCEPTED，写/激活只读 ACL，`withCopy=true` 时复制文档与最新数据记录并记录 `copyDocumentId`，通知下发人；返回 `{"ok": true}` |
| POST | `/api/distributions/{id}/reject` | Path：`id`；Body：`userId`(Long，必须为目标接收人) | 拒绝下发：PENDING -> REJECTED，通知下发人；返回 `{"ok": true}` |
| POST | `/api/distributions/{id}/revoke` | Path：`id`；Body：`userId`(Long，必须为下发人 `sourceOwnerId`) | 撤销已接收的下发：ACCEPTED -> REVOKED，撤销 ACL，副本文档状态置 `REVOKED`，通知接收人；返回 `{"ok": true}` |
| GET | `/api/distributions/mine` | Query：`userId`(Long，必填)、`box`(String，可空；`sent` 查我发出的，其余查我收到的) | 我的下发列表：`[{id, documentId, sourceOwnerId, targetUserId, direction, withCopy, copyDocumentId, aclId, status, createdAt}]` |
| GET | `/api/documents/{id}/view` | Path：`id`(documentId)；Query：`userId`(Long，必填) | 只读查看：校验 `document_acl` 中存在未过期 ACTIVE 授权，否则 403/40302；返回文档信息与最新数据记录：`{id, title, docType, status, categoryId, workspaceId, dataRecordId, payload, confidence}` |
| POST | `/api/documents/acl/expire` | 无 | 手动触发 ACL 到期回收：把 `document_acl` 中 `status='ACTIVE'` 且 `expires_at <= NOW()` 的行批量置为 `EXPIRED`（记录 `revoked_at`），逐条写 `action='ACL_EXPIRE'` 审计；返回 `{"expiredCount": n}` |

说明：应用启用定时任务（`@EnableScheduling`），按 `acl.expiry.scan-ms`（默认 `60000` 毫秒）周期调用同一到期回收逻辑；`acl.expiry.enabled`（默认 `true`）可关闭定时扫描。`GET /api/documents/{id}/view` 中的 `hasExplicitGrant` 查询时判过期保留为双保险。

## 8. 审计 AuditController

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/audit-logs` | Query：`traceId`(String，可空)、`operatorId`(Long，可空)、`targetType`(String，可空)、`targetId`(Long，可空)、`limit`(Integer，可空，默认 50，范围 1-200) | 按 id 倒序查询审计日志：`[{id, operatorId, action, targetType, targetId, dataScope, purpose, traceId}]` |
| POST | `/api/audit-logs/cross-scope-read` | Body：`operatorId`(Long)、`targetType`(String)、`targetId`(Long)、`dataScope`(String)、`purpose`(String) | 登记跨范围读取审计（action=`CROSS_SCOPE_READ`）；返回 `{"id": Long}`；参数非法时返回 400 `{"error": "..."}` |

## 9. 提效看板 MetricsController

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/metrics/efficiency` | 无 | 返回 `{totalTasks, successRate, reviewCount, reviewRate, agentRunCount, agentSuccessCount, agentClosureRate, totalTokens, totalCost, p95DurationMs}` |

### 9.1 运行时监控 Actuator / Prometheus

`GET /api/metrics/efficiency` 仍是业务结果看板（从 MySQL 现算）；运行时监控由 Spring Boot Actuator 暴露：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/actuator/health` | 健康检查 |
| GET | `/actuator/metrics` | Micrometer 指标列表与单项查询 |
| GET | `/actuator/prometheus` | Prometheus 文本格式指标；含 `http_server_requests_seconds` 直方图（`http_server_requests_seconds_bucket`）、`jvm_memory_used_bytes` 等，公共标签 `application=worknexus` |

Prometheus 抓取配置示例（compose 内已提供 `monitoring/prometheus.yml`，每 15s 抓取 `app:8080/actuator/prometheus`）：

```yaml
scrape_configs:
  - job_name: worknexus
    metrics_path: /actuator/prometheus
    scrape_interval: 15s
    static_configs:
      - targets: ['app:8080']
```

`monitoring/alerts.yml` 定义三条告警：`WorknexusDown`（`up{job="worknexus"} == 0` 持续 1m）、`HighHttp5xxRate`（5xx 请求比例 > 0.05 持续 2m）、`HighP95Latency`（HTTP P95 > 1s 持续 2m）。compose 同时启动 Prometheus（`http://localhost:9090`）与 Grafana（`http://localhost:3000`，`admin` 口令来自本机 `.env` 的 `GRAFANA_ADMIN_PASSWORD`）；Grafana 自动配置 Prometheus 数据源与 `WorkNexus` 看板（请求速率、P95 延迟、JVM 堆、up）。

压测可运行 `bash scripts/loadtest.sh`（环境变量 `BASE_URL`、`CONCURRENCY`、`ROUNDS`、`MAX_P95_MS`、`OUT_DIR`），结果 JSON 只写临时目录，不入仓。

## 10. MCP Server `/mcp`

JSON-RPC 2.0 子集，统一入口：`POST /mcp`，请求体包含 `jsonrpc`、`id`、`method`、`params`（可选）。

| method | params | 说明 |
| --- | --- | --- |
| `initialize` | 可空 | 返回 `result: {protocolVersion: "2024-11-05", capabilities: {tools: {}}, serverInfo: {name: "worknexus", version: "0.1.0"}}` |
| `notifications/initialized` | 可空 | 通知，返回空对象 `{}` |
| `tools/list` | 可空 | 返回 `result.tools`：三个工具的 `name`、`description`、`inputSchema` |
| `tools/call` | `name`：工具名；`arguments`：工具参数对象 | 返回 `result: {content: [{type: "text", text: "..."}], isError: boolean}`；工具执行异常时 `isError=true` 且 `text` 为错误信息 |

可用工具：

| 工具名 | arguments | 说明 |
| --- | --- | --- |
| `submit_import` | 必填：`workspaceId`、`operatorId`、`fileName`；可选：`mime`、`sizeBytes`、`sourceType`（默认 `UPLOAD_DOC`）、`importMode`（默认 `FULL_PIPELINE`）、`payloadJson`（默认 `{}`）、`traceId` | 调用导入逻辑；`text` 为 JSON 字符串：`{"documentId": ..., "dataRecordId": ..., "traceId": "..."}` |
| `query_documents` | 可选：`keyword`（标题关键字）、`limit`（默认 10，最大 50） | 按 id 倒序查询文档；`text` 为 JSON 数组字符串：`[{id, title, doc_type, status, workspace_id, created_at}]` |
| `create_task_draft` | 必填：`name`、`itemsJson`；可选：`deptId`、`createdBy` | 创建任务书模板草稿；`text` 为 JSON 字符串：`{"templateId": ...}` |

未知 method 返回 JSON-RPC 错误：`{"jsonrpc":"2.0","id":...,"error":{"code":-32601,"message":"Method not found: ..."}}`。未知工具名会抛参数异常（HTTP 400，`40001`）。

## 10.1 Agent 工具 search_similar_docs

向量检索同类历史文档与经验案例（内部 Agent 工具，`ToolRegistry` 注册名 `search_similar_docs`）。

- 入参 JSON：`text`（查询文本）；缺省时依次回退 `docType`、`normalizedText`。
- 行为：当 `VECTOR_PROVIDER=qdrant` 时调用 Qdrant 检索（`limit=5`，`score_threshold=0.35`）；`stub`（默认）或 Qdrant 不可用时返回空结果，不抛异常。
- 向量模型权重：`worknexus.vector.model-path`（`VECTOR_MODEL_PATH`，默认空）非空且目录内 `bge-small-zh.onnx`、`bge-small-zh-tokenizer.json` 均存在时，从外挂目录加载 `ExternalBgeSmallZhEmbeddingModel`（CLS 池化、512 维，与内置模型向量一致）；否则回退 classpath 内置 `BgeSmallZhEmbeddingModel`。
- 返回结构（无论真实检索或 stub 均为新结构）：

```json
{
  "tool": "search_similar_docs",
  "matches": 1,
  "items": [
    {
      "score": 0.8123,
      "payload": {
        "docType": "周报表",
        "documentId": 1,
        "dataRecordId": 2,
        "failurePattern": "CLASSIFY_UNCERTAIN",
        "strategy": "{\"and\":[]}",
        "source": "experience_case"
      }
    }
  ],
  "status": "OK"
}
```

- 字段：`matches` 为命中条数（与 `items` 长度一致）；`items[].score` 为 Qdrant 相似度分数；`items[].payload` 为索引时写入的 payload（经验案例 `source=experience_case` 含 `docType`/`documentId`/`dataRecordId`/`failurePattern`/`strategy`，文档索引 `source=document` 含 `docType`/`documentId`/`dataRecordId`）。
- 工具内部异常时降级为旧格式：`{"tool":"search_similar_docs","matches":0,"status":"OK"}`。

## 11. 错误码表

| HTTP 状态 | 错误码 / 响应字段 | 含义 | 典型场景 |
| --- | --- | --- | --- |
| 403 | `code="40302"`，`message="无只读访问授权"` | 无只读授权 | `GET /api/documents/{id}/view` 时用户没有未过期的 ACTIVE ACL（未接收下发、已撤销、已过期等） |
| 403 | `code="40303"`，`message="禁止下级向上级下发文档"` | 下发方向校验拒绝 | `POST /api/documents/{id}/distribute` 源用户为目标用户的下级（组织树或角色树判定），同时写入 `DISTRIBUTE_DIRECTION_DENIED` 审计 |
| 409 | `{"message": "回归阻断：..."}` | 评测回归阻断 | `POST /api/eval/runs` 本次保真度低于最新基线超过容差 0.02，事务回滚 |
| 409 | `code="40901"`，`message="顶级账户已存在"` | 顶级账户唯一约束 | `POST /api/bootstrap/top-admin` 已存在 `is_top_admin=1` 的用户时拒绝重复创建 |
| 404 | `code="40401"`，`message="通知不存在"` | 通知不存在或非本人 | `POST /api/notifications/{id}/read` 找不到通知或通知不属于当前用户 |
| 404 | `code="40402"`，`message="帖子不存在或不可见"` | 帖子不存在或不可见 | 论坛帖子详情、评论、点赞、取消点赞对不存在或当前用户不可见的帖子统一返回 404 `40402` |
| 400 | `code="40001"`，`message=...` | 参数错误 | JSON 非法、必填字段缺失、枚举/范围非法（如 `itemsJson`/`attachmentsJson` 非 JSON 数组、`progress` 超出 0-100、无效 `mode`/`status`、`expiresAt` 格式错误等）；`POST /api/audit-logs/cross-scope-read` 的参数错误返回 `{"error": "..."}`；`POST /api/bootstrap/top-admin` 用户名为空/长度不在 3-64 或口令为空/不足 8 位；F3 控制台分发/启停/审批参数与状态非法（含 `tier=TOP`、停用顶级账户、审批单不存在或已处理） |
| 403 | `code="40304"`，`message="权限不足"` | 权限不足 | 已认证但缺少接口所需权限，如 UPPER/LOWER 访问 `/api/console/**` 或 `POST /api/approvals/{id}/decision` |

## 12. 登录鉴权与 RBAC（W9-1）

默认关闭（`worknexus.auth.enabled=${AUTH_ENABLED:false}`），关闭时所有接口与既有行为保持不变；设置 `AUTH_ENABLED=true` 后完整生效。

配置项（`application.yml` 的 `worknexus.auth.*`）：

| 配置 | 默认 | 说明 |
| --- | --- | --- |
| `enabled` | `false` | 是否启用鉴权过滤器与 RBAC |
| `secret` | 空 | 令牌 HMAC-SHA256 签名密钥；启用且为空时启动生成进程内随机密钥并打印 WARN（重启后旧令牌失效） |
| `token-ttl-ms` | `7200000` | 令牌有效期（毫秒） |
| `bootstrap-password` | 空 | 仅开发便利：非空时启动为 `password_hash IS NULL` 的 `ACTIVE` 用户写入该口令的 PBKDF2 哈希；仓库不保存任何口令 |

### 登录 / 当前用户

| 方法 | 路径 | 请求体 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/auth/login` | `{username, password}` | 校验 `user.status=ACTIVE` 与 `password_hash`（PBKDF2WithHmacSHA256，格式 `pbkdf2_sha256$iterations$saltB64$hashB64`）；返回 `{token, userId, username, roles, permissions, expiresAt, tier}`（`expiresAt` 为毫秒时间戳，`tier` 为 `TOP`/`UPPER`/`LOWER`）；口令错误/用户不存在/禁用返回 401 `{"code":"40100","message":"用户名或口令错误"}` |
| GET | `/api/auth/me` | 无 | 需 `Authorization: Bearer <token>`；返回 `{userId, username, roles, permissions, tier}` |

层级 `tier` 推导规则：角色编码含 `CEO` 为 `TOP`，含 `VP` 或 `DEPT_MANAGER` 为 `UPPER`，其余为 `LOWER`。

令牌格式：`base64url(payload).base64url(HMAC-SHA256(payload))`，payload 为 JSON `{uid, username, exp}`（`exp` 毫秒），常量时间比对签名；无效/过期/篡改返回 401 `{"code":"40100","message":"未登录或令牌无效"}`。

### 首次访问 bootstrap

应用启动时不再静默创建 `ceo` 账号；数据库层通过 `user.is_top_admin` 唯一索引 `uk_user_top_admin` 保证最多存在一个顶级账户（普通账号该列为 `NULL`，不受唯一索引限制）。

| 方法 | 路径 | 请求体 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/bootstrap/state` | 无 | 无需令牌；返回 `{initialized: boolean, topAdminExists: boolean}`。`initialized` 以存在 `is_top_admin=1` 且 `status=ACTIVE` 的用户为准；`topAdminExists` 以存在任意 `is_top_admin=1` 用户为准 |
| POST | `/api/bootstrap/top-admin` | `{username, password, realName?}` | 无需令牌；校验用户名非空且长度 3-64、口令非空且长度 8-128；已存在顶级账户返回 409 `{"code":"40901","message":"顶级账户已存在"}`；否则在同一事务内确保 `code=CEO` 且 `data_scope=ALL` 的角色与根部门、插入 `user`（`is_top_admin=1`、`status=ACTIVE`、`password_hash` 为 PBKDF2 哈希）、绑定 `user_role` 到 CEO 角色并写入 `audit_log(action='TOP_ADMIN_CREATED')`；返回 `{"userId": Long, "username": String, "roles": ["CEO"]}`，不返回任何口令或哈希 |

### RBAC 与过滤器

启用后 `AuthFilter` 放行 `POST /api/auth/login`、`GET /api/bootstrap/state`、`POST /api/bootstrap/top-admin`、`/actuator/**`、`/mcp`（及非 `/api/**` 路径）；其余 `/api/**` 需有效 Bearer 令牌，解析出的 `userId` 写入 `CurrentUser` ThreadLocal 并在过滤器 `finally` 清理。权限解析从 `user_role` 取角色，沿 `role.parent_id` 向上继承：无自身显式授权（非 `DENIED`）的角色继承最近父角色权限；链上任意角色 `grant_type=DENIED` 的权限码一律剔除。

| 所需权限 | method + path |
| --- | --- |
| `doc:read` | GET `/api/documents/**`、`/api/imports/**`、`/api/pipeline/**`、`/api/tasks/**`、`/api/chat/**`、`/api/audit/**`、`/api/audit-logs/**`、`/api/eval/**`、`/api/metrics/**`、`/api/files/**`、`/api/distributions/**` |
| `doc:write` | POST/PUT/DELETE `/api/imports/**`、`/api/pipeline/**`、`/api/files/**`、`/api/documents/**`、`/api/classify/**`、`/api/smart-classify/**` |
| `doc:distribute` | POST `/api/distribution/**`、`/api/distributions/**`、`/api/documents/**/share`、`/api/documents/**/distribute` |
| `task:write` | POST/PUT `/api/tasks/**`、`/api/reviews/**` |
| `user:manage` / `role:manage` | `/api/users/**` 或 `/api/user/**` / `/api/roles/**` 或 `/api/role/**`（管理端点保留映射） |
| `top:console` | `/api/console/**`（任意方法）、`POST /api/approvals/{id}/decision` |

已认证但缺少所需权限返回 403 `{"code":"40304","message":"权限不足"}`。`top:console` 由 V7 迁移写入并授予 `code=CEO` 角色；UPPER/LOWER 访问 `/api/console/**` 或审批决定接口均返回 403 `40304`。`/api/notifications/**` 与 `/api/forum/**` 不新增权限码，仅要求已登录。

## 13. 顶级控制台与审批（F3）

所有接口需有效 Bearer 令牌；`/api/console/**` 仅拥有 `top:console` 的顶级账户（`tier=TOP`）可访问，非顶级返回 403 `{"code":"40304","message":"权限不足"}`。

### 顶级控制台 ConsoleController

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/console/summary` | 无 | 真实 SQL 统计，返回 `{userCount, tierCounts:{TOP,UPPER,LOWER}, pendingApprovals, documentCount, taskCount, auditCount}`；`taskCount` 统计 `process_task` 行数，`auditCount` 统计 `audit_log` 行数 |
| GET | `/api/console/users` | 无 | 返回用户列表 `[{userId, username, realName, deptId, status, roles, tier, isTopAdmin, createdAt}]`；不返回任何口令或哈希 |
| POST | `/api/console/users` | Body：`{username, password, realName?, tier:"UPPER"\|"LOWER", deptId?}` | 创建分发账号：校验用户名 3-64 且唯一、口令非空且长度 8-128、`tier` 只能为 `UPPER` 或 `LOWER`（传 `TOP` 返回 400 `40001`）；`UPPER` 绑定 `VP` 角色，`LOWER` 绑定 `STAFF` 角色；`deptId` 省略用根部门，给定则必须存在；同一事务写 `user`（`is_top_admin=NULL`、`status=ACTIVE`、PBKDF2 哈希）、`user_role`、`approval`（`apply_type='ROLE'`、`applicant_id=approver_id=顶级`、`status='APPROVED'`、`payload` 含 `username/tier/roleCode`）与 `audit_log(action='TOP_DISTRIBUTED_ACCOUNT')`；返回 `{userId, username, tier, roles}`，不含口令或哈希 |
| PATCH | `/api/console/users/{id}/status` | Path：`id`(userId)；Body：`{status:"ACTIVE"\|"DISABLED"}` | 启停账号；禁止停用 `is_top_admin=1` 的顶级账户或当前登录者本人（400 `40001`）；写 `audit_log(action='TOP_TOGGLE_USER_STATUS')`；返回 `{userId, status}`；停用后该账号登录返回 401 `40100` |
| GET | `/api/console/approvals` | 无 | 按 `id` 倒序返回审批列表 `[{id, applyType, applicantId, approverId, payload, status, createdAt, handledAt}]` |
| GET | `/api/console/audit` | 无 | 返回最近 50 条审计 `[{id, operatorId, action, targetType, targetId, createdAt}]`（按 `id` 倒序） |

### 审批 ApprovalController

| 方法 | 路径 | 请求体 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/approvals` | Body：`{applyType:"ROLE"\|"DEPT"\|"POSITION", payload: Object}` | 所有已登录用户可提交；插入 `status='PENDING'` 的 `approval`，`applicant_id=当前登录用户`、`approver_id=顶级账户 id`；返回审批单对象 `{id, applyType, applicantId, approverId, payload, status, createdAt, handledAt}`；`applyType` 非法返回 400 `40001` |
| POST | `/api/approvals/{id}/decision` | Body：`{decision:"APPROVED"\|"REJECTED"}` | 仅顶级可调用（`top:console` 权限约束，非顶级返回 403 `40304`）；审批单不存在或已处理返回 400 `40001`；更新 `status`、`handled_at`、`approver_id` 并写 `audit_log(action='TOP_DECIDE_APPROVAL', target_type='APPROVAL')`；返回审批单对象 |

F3 错误场景汇总：

| HTTP 状态 | 错误码 | 场景 |
| --- | --- | --- |
| 400 | `40001` | 创建账号参数非法（用户名长度、重复用户名、口令长度、`tier=TOP` 或非 `UPPER/LOWER`、部门不存在）、停用顶级账户或本人、审批 `applyType`/`decision` 非法、审批单不存在或已处理 |
| 403 | `40304` | UPPER/LOWER 访问 `/api/console/**`、创建控制台账号、调用审批决定接口 |
| 401 | `40100` | 账号被停用（`status=DISABLED`）后登录；停用后旧令牌访问任意受保护接口 |

## 14. 社交论坛与通知中心（F4）

所有接口需有效 Bearer 令牌；`/api/notifications/**` 与 `/api/forum/**` 仅要求已登录，不新增权限码。返回中的 `createdAt` 均为 ISO 文本（与 `ConsoleService` 一致）。

### 论坛 ForumController

可见性规则（服务层统一判定，列表、详情、评论、点赞、搜索全部使用同一套判定）：

| 可见性 | 可见范围 |
| --- | --- |
| `COMPANY` | 所有登录用户可见 |
| `DEPT` | 帖子作者与查看者处于同一部门子树（`dept` 表自顶向下包含自身），且查看者层级权重不低于作者（TOP=3、UPPER=2、LOWER=1）；上级能看到下级树内动态，下级看不到上级的 DEPT 帖 |
| `PRIVATE` | 仅作者本人可见 |

不可见时：详情、评论、点赞、取消点赞统一返回 404 `{"code":"40402","message":"帖子不存在或不可见"}`（不泄露存在性）；列表中直接不返回该帖。

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/forum/topics` | 无 | 返回话题列表 `[{id, name, description, postCount}]`，`postCount` 为当前用户可见的帖子数；默认话题由 V8 迁移写入：`1 公告`、`2 技术交流`、`3 工作日常` |
| GET | `/api/forum/posts` | Query：`topicId?`、`q?`、`page=1`、`size=20` | 返回 `{items:[PostSummary], total, page, size}`；按 `id DESC` 排序；`q` 非空时对 `post.title`、`post.content` 做不区分大小写的 LIKE 匹配；结果先过可见性过滤再分页；分页参数非法回落 page=1、size=20，size 上限 100。`PostSummary` 字段：`id, topicId, topicName, authorId, authorName, authorTier, title, excerpt(前 140 字符), visibility, commentCount, likeCount, likedByMe, createdAt`；`authorName` 取 `user.real_name`，为空时取 `user.username` |
| POST | `/api/forum/posts` | Body：`{topicId?, title, content, visibility?}` | 发帖返回 201 + `PostDetail`（`comments` 为空数组）；校验 `title` 非空且 <=200、`content` 非空且 <=20000、`visibility` 为空默认 `COMPANY` 且只接受 `COMPANY/DEPT/PRIVATE`、`topicId` 非空时必须存在，失败返回 400 `40001` |
| GET | `/api/forum/posts/{id}` | Path：`id`(postId) | 返回 `PostDetail` = `PostSummary` 字段 + `content`（完整正文）+ `comments:[{id, authorId, authorName, authorTier, content, createdAt}]`（按 `id ASC`）；不可见或不存在返回 404 `40402` |
| POST | `/api/forum/posts/{id}/comments` | Body：`{content}` | 发表评论返回 201 + `{id, postId, authorId, authorName, authorTier, content, createdAt}`；`content` 非空且 <=2000，否则 400 `40001`；帖子不可见返回 404 `40402`；评论内容中匹配 `@用户名`（正则 `@([A-Za-z0-9_.-]{2,32})`）时，对每个能查到且不是评论者本人的用户写一条 `MENTION` 通知（同一评论重复 @ 同一人只写一条），title 为 `{评论者姓名} 在帖子「{帖子标题}」中提到了你`，payload 为 `{"postId":..,"commentId":..,"fromUserId":..,"fromName":".."}` |
| POST | `/api/forum/posts/{id}/like` | 无 | 点赞，返回 `{liked:true, likeCount}`；重复点赞幂等，`likeCount` 由 `COUNT(*)` 实时统计；帖子不可见返回 404 `40402` |
| DELETE | `/api/forum/posts/{id}/like` | 无 | 取消点赞，返回 `{liked:false, likeCount}`；重复取消幂等；帖子不可见返回 404 `40402` |

### 通知中心 NotificationController

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/notifications` | Query：`unreadOnly=false`、`page=1`、`size=20` | 返回 `{items:[NotificationItem], unreadCount, total}`；按 `id DESC` 排序；`NotificationItem` 字段：`id, type, title, payload, read(boolean), createdAt`；`payload` 按原始 JSON 结构返回（不二次转义）；分页参数非法回落 page=1、size=20，size 上限 100；`total` 为当前筛选条件下的总条数 |
| GET | `/api/notifications/unread-count` | 无 | 返回 `{unreadCount}` |
| POST | `/api/notifications/{id}/read` | Path：`id`(notificationId) | 仅能标记自己的通知为已读，返回 `{id, read:true, unreadCount}`；不存在或非本人返回 404 `{"code":"40401","message":"通知不存在"}` |
| POST | `/api/notifications/read-all` | 无 | 当前用户全部未读标记为已读，返回 `{updated, unreadCount:0}` |

通知事件监听（`NotificationEventListener`）：以当前请求用户 `CurrentUser` 为接收人写入 `notification`，无当前用户时跳过，监听器异常吞掉并记录 warn 日志，不影响业务流程。

| 领域事件 | 通知 type | 通知 title | payload |
| --- | --- | --- | --- |
| `ReconstructFinishedEvent(taskId, documentId)` | `PIPELINE_RECONSTRUCTED` | `文档重构完成：任务 {taskId}` | `{"taskId":..,"documentId":..,"postId":null}` |
| `ClassifiedEvent(taskId, documentId, categoryId, basisType, confidence)` | `DOC_CLASSIFIED` | `文档分类完成：分类 {categoryId}` | `{"taskId":..,"documentId":..,"categoryId":..,"basisType":".."}` |
| `ReviewCorrectedEvent(reviewId, documentId, correctedCategoryId)` | `REVIEW_CORRECTED` | `复核已改判：复核单 {reviewId}` | `{"reviewId":..,"documentId":..,"correctedCategoryId":..}` |

F4 错误场景汇总：

| HTTP 状态 | 错误码 | 场景 |
| --- | --- | --- |
| 400 | `40001` | 发帖/评论参数非法（标题或正文为空、长度超限、`visibility` 非 `COMPANY/DEPT/PRIVATE`、`topicId` 不存在） |
| 404 | `40401` | 通知不存在或不属于当前用户 |
| 404 | `40402` | 帖子不存在或当前用户不可见（详情、评论、点赞、取消点赞） |
| 401 | `40100` | 未携带有效 Bearer 令牌 |

## 15. 智能体助手（F5）

所有接口需有效 Bearer 令牌；`/api/assistant/**` 不新增权限码，仅要求已登录。会话、消息、结果只属于创建者本人，非本人访问统一返回 404 `40403`（不泄露存在性，TOP 也不能查看他人的助手会话与结果）；`assistant_session`、`assistant_message`、`assistant_result` 表的读取均按当前用户过滤。返回中的 `createdAt`/`updatedAt` 为 ISO 文本；`confidence` 为数值或 null。

### 会话接口

| 方法 | 路径 | 请求体 / 查询参数 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/assistant/sessions` | Body：`{title?}` | 创建会话返回 201 `{id, title, createdAt}`；`title` 为空默认 `新会话`，最长 120 字符（超限 400 `40001`）；创建时 `trace_id` 为 null |
| GET | `/api/assistant/sessions` | 无 | 返回当前用户会话 `[{id, title, createdAt, updatedAt, messageCount}]`，按 `id DESC` |
| GET | `/api/assistant/sessions/{id}` | Path：`id`(sessionId) | 返回 `{id, title, createdAt, updatedAt, messages:[MessageItem], results:[ResultItem]}`；消息按 `id ASC`。`MessageItem` = `{id, role, kind, content, resultId, traceId, citations, createdAt}`（`citations` 解析为结构化 JSON 数组，无则 `[]`）；`ResultItem` = `{resultId, sessionId, taskId, documentId, dataRecordId, traceId, fileName, status, taskStatus, categoryId, categoryName, confidence, reviewId, finalCategoryId, evalDatasetId, summary, createdAt}` |

### 提问接口（已归档资料检索与权限过滤）

| 方法 | 路径 | 请求体 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/assistant/sessions/{id}/messages` | Body：`{content}` | 返回 200 `{messages:[userMessage, replyMessage], citations:[Citation], filteredOut}`；`content` 非空且 <=2000（否则 400 `40001`）；标题仍为 `新会话` 时改为 `content` 前 24 个字符。检索：`VectorStoreService.search(content, 8)` + 词法兜底（`document.title`/`doc_type` LIKE 或 `CAST(id AS CHAR) = ?`，`ORDER BY id DESC LIMIT 20`，分数 0.5），同文档取高分去重后逐条权限过滤，最多保留 5 条，被丢弃条数记入 `filteredOut`。权限规则（满足其一即可）：层级 `TOP`；查看者为该文档 `file_asset.uploader_id`；`document_acl` 存在 `user_id=查看者 AND status='ACTIVE' AND (expires_at IS NULL OR expires_at > NOW())`；`document.biz_dept_id` 属于查看者所在部门子树（`dept.parent_id` 自顶向下，`dept_id` 为 null 时该条不成立）。`Citation` = `{documentId, title, docType, score, source}`，`source` 为 `VECTOR` 或 `LEXICAL`。有条目回复 `为你找到 N 条你有权限查看的相关资料：` 并逐条编号列出 `《标题》（类型：docType）`；无条目回复 `暂时没有找到你有权限查看的相关资料。你可以直接上传文件或粘贴数据让我处理，或换一个关键词再问。`；不调用外部 LLM。回复消息写入 `citations` JSON 与 `traceId`（`ai-` + UUID 去横线，已有会话 trace 则沿用并回写）；写入 USER/ASSISTANT 两条 `kind='TEXT'` 消息并更新会话 `updated_at` |

### 提交处理接口（导入 + 完整流水线 + 待确认结果）

| 方法 | 路径 | 请求体 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/assistant/sessions/{id}/submit` | Body：`{fileAssetId?, fileName?, text?, payloadJson?}` | 返回 201 `ResultItem` + `steps`（同 3.5 steps 数组）。`fileAssetId` 与 `text` 至少提供一种，同时给时以 `fileAssetId` 为准，`text` 非空且 <=10000（否则 400 `40001`）。`fileAssetId` 路径校验 `file_asset` 存在且 `uploader_id=当前用户` 或当前用户为 TOP，否则 404 `40403`；`ImportRequest` 使用该资产 `workspace_id`（空则 1）、`operatorId=当前用户`、`sourceType=UPLOAD_DOC`、`importMode=FULL_PIPELINE`、`traceId`（`ai-` + UUID 去横线，会话已有则沿用并回写）、默认 `payloadJson={"doc_type":"file","fileName":"<asset.file_name>"}`。`text` 路径先以 UTF-8 写入对象存储 `assistant/<userId>/<uuid>.txt`，在 `file_asset` 插入一行（`workspace_id=1`、`uploader_id=当前用户`、`file_name="assistant-note-<时间戳>.txt"`、`mime='text/plain'`、`size_bytes`、`import_mode='FULL_PIPELINE'`），再以新 `fileAssetId` 组装 `ImportRequest`，默认 `payloadJson={"doc_type":"text","content":"<原文 JSON 转义>"}`。调用 `ImportService.importDocument` 与 `PipelineOrchestrator.runFullPipeline` 得到 `documentId`/`dataRecordId`/`taskId`；读取 `process_task.status` 记 `taskStatus`，`data_record.category_id`/`confidence` 与 `category.name` 记 `categoryId`/`categoryName`，待复核行取 `review_queue` 中 `data_record_id=? AND status='PENDING'` 最新一条记 `reviewId`。结果状态：`taskStatus` 为 `DONE` 或 `MANUAL_REVIEW` 时 `PENDING_CONFIRM`，其它为 `FAILED`。`summary` 为确定性中文：`DONE` 且分类有值 `已处理《fileName》，分类为「categoryName」（置信度 0.xx）。请确认是否采纳。`；`DONE` 无分类 `已处理《fileName》，暂未匹配到分类（置信度 0.xx），可以采纳、改判分类或驳回。`；`MANUAL_REVIEW` `《fileName》在自动处理中被转人工确认（原因见步骤轨迹），请查看步骤后选择改判或驳回。`；`FAILED` `《fileName》处理失败，请查看步骤轨迹中的错误信息。`。写入 `assistant_result` 一行与两条消息（USER `kind='FILE'`，内容 `上传文件：<fileName>` 或 `提交文本：<前 60 字符>`；ASSISTANT `kind='RESULT'`，`content=summary`，`result_id` 指向结果，带 `trace_id`）；更新会话 `updated_at`，若标题为 `新会话` 且本次为首条消息则改为 `处理：<fileName 前 20 字符>`；写 `audit_log(action='ASSISTANT_SUBMIT')` |

### 结果确认接口（采纳 / 改判 / 驳回）

以下接口均校验结果属于当前用户且 `status='PENDING_CONFIRM'`：不存在或非本人返回 404 `40403`，状态不符返回 409 `40902`。三者都会向所属会话写入一行 `role='ASSISTANT'`、`kind='TEXT'` 的消息（`result_id` 指向该结果），并写 `audit_log`（`operator_id=当前用户`、`target_type='ASSISTANT_RESULT'`、`target_id=结果 id`、`trace_id=结果 traceId`、`data_scope='SELF'`）。

| 方法 | 路径 | 请求体 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/assistant/results/{id}/accept` | 无 | 返回 `{resultId, status:"CONFIRMED", reviewStatus}`；若结果 `reviewId` 非空且对应 `review_queue` 状态为 `PENDING`，调用 `ReviewService.approveAgent(reviewId)` 并返回 `reviewStatus="APPROVED"`，否则 `reviewStatus=null`；更新结果 `status='CONFIRMED'`；写 `audit_log(action='ASSISTANT_ACCEPT')`；写入确认消息 `已采纳本次处理结果。` |
| POST | `/api/assistant/results/{id}/revise` | Body：`{correctedCategoryId?, correctedCategoryName?, humanPayload?, ruleExpr?}` | 返回 `{resultId, status:"REVISED", evalDatasetId, categoryId, reviewId}`。分类解析：`correctedCategoryId` 非空时必须存在于 `category`（不存在 400 `40001`）；否则 `correctedCategoryName` 非空时去空格且 <=64，按名称查询，查不到则插入 `category(parent_id=NULL, name, sort=100, auto_classify=0)`；两者都空返回 400 `40001`。复核行：`reviewId` 非空且状态为 `PENDING` 复用，状态非 `PENDING` 返回 409 `40902`；否则插入 `review_queue(reason='ASSISTANT_REVISE', status='PENDING')`。`humanPayload` 为空时使用 `{"assistant":"revised","correctedCategoryId":<id>}`；调用 `ReviewService.submit(reviewId, humanPayload, categoryId, ruleExpr)` 回流 `eval_dataset` 并回写 `data_record.category_id`；更新结果 `status='REVISED'`、`final_category_id`、`eval_dataset_id`、`review_id`；写 `audit_log(action='ASSISTANT_REVISE')`；写入确认消息 `已按改判分类「<名称>」回流到评测集。` |
| POST | `/api/assistant/results/{id}/reject` | Body：`{reason?}` | 返回 `{resultId, status:"REJECTED", reviewId}`。复核行处理同改判（新建时 `reason='ASSISTANT_REJECT'`），调用 `ReviewService.reject(reviewId, reason)`（不写 `eval_dataset`），更新结果 `status='REJECTED'`、`review_id`；写 `audit_log(action='ASSISTANT_REJECT')`；写入确认消息 `已驳回本次处理结果。` |

### 查询接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/assistant/results/{id}` | 返回 `ResultItem` 全字段 + `steps`（见下）+ `agentSteps` + `reviewStatus`（`review_queue` 当前 status，无则 null）；非本人或不存在 404 `40403` |
| GET | `/api/assistant/results/{id}/steps` | 返回 `{resultId, taskId, traceId, taskStatus, steps:[{stepName, status, durationMs, snapshotKey, errMsg, createdAt}], agentSteps:[{runId, runStatus, triggerReason, seq, toolName, thought, durationMs}], snapshots:[stepName 有 snapshotKey 的列表]}`；`steps` 来自 `task_step`（`WHERE task_id=? ORDER BY id ASC`），`agentSteps` 来自 `agent_run LEFT JOIN agent_step`（`WHERE agent_run.task_id=? ORDER BY agent_step.seq ASC`）；快照正文继续用 `GET /api/tasks/{taskId}/snapshots/{step}` 读取 |
| GET | `/api/assistant/results/pending` | 当前用户 `status='PENDING_CONFIRM'` 的结果列表 `[ResultItem]`，按 `id DESC`，最多 20 条 |
| GET | `/api/assistant/categories` | `category` 表全部类目 `[{id, name}]`，按 `id` 升序，供改判下拉与新建分类 |
| GET | `/api/assistant/tools` | 返回 `{count, tools:[{name, description}]}`，来自 `ToolRegistry`，按注册顺序 |

F5 错误码汇总（`/api/assistant/**` 仅要求已登录，未携带有效令牌返回 401 `40100`）：

| HTTP 状态 | 错误码 | 场景 |
| --- | --- | --- |
| 400 | `40001` | 参数非法：会话标题超 120 字符；提问 `content` 为空或超 2000 字符；提交缺少 `fileAssetId` 与 `text` 或 `text` 为空/超 10000 字符；改判缺少分类或 `correctedCategoryId` 不存在、`correctedCategoryName` 超 64 字符；`humanPayload` 非 JSON 对象 |
| 404 | `40403` | 会话、处理结果、文件资产不存在或不属于当前用户（非本人一律不泄露存在性，TOP 也不能访问他人助手会话/结果） |
| 409 | `40902` | 结果当前状态不是 `PENDING_CONFIRM`（重复采纳/改判/驳回）或改判/驳回时复核单已处理 |

## 16. 个人空间、资料库与治理补齐（F6）

新增迁移 `V10__f6_me_export.sql`：`eval_dataset.frozen`、`task_assignment.overdue_notified`、`export_request` 表。手机号采用 AES/GCM 加密：`user.phone_cipher` 存二进制密文，`user.phone` 仅存 `138****5678` 脱敏值；密钥取 `worknexus.phone.cipher-key`（环境变量 `PHONE_CIPHER_KEY`）。

### 个人空间

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/me/profile` | `{userId, username, realName, tier, deptId, deptName, phoneMasked, email, roles}` |
| GET | `/api/me/phone` | `{phone}` 解密完整手机号并写 `PHONE_DECRYPT` 审计（data_scope `SELF`） |
| GET | `/api/me/profile-views?limit=50` | 谁看过我的信息：来自 `audit_log` 中 `action='CROSS_SCOPE_READ'`、`target_type='USER'`、`target_id=当前用户` 的记录 |
| GET | `/api/me/tasks` | `{counts:{todo,doing,done,blocked,overdue}, items:[...]}`：本人分派任务，未完成优先、截止时间升序 |
| GET | `/api/profiles/{id}?purpose=` | 查看他人名片；本人返回且不写审计；他人必须提供非空 `purpose`，TOP 可看全员（scope `ALL`），UPPER 仅可看本部门子树（scope `DEPT_TREE`），LOWER 拒绝 403 `40304`；成功后写 `CROSS_SCOPE_READ` 审计 |

### 导出二次确认

| 方法 | 路径 | 请求体 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/exports` | `{resource:'MY_FILES'\|'MY_TASKS', format?:'CSV', purpose?}` | 201 `{exportId, resource, format, status:'PENDING_CONFIRM', rowCount, expiresAt}`；有效期 10 分钟 |
| POST | `/api/exports/{id}/confirm` | 无 | 200 `{exportId, status:'CONFIRMED', fileName, rowCount, content}`；首次确认写 `DATA_EXPORT` 单独审计（data_scope `SELF`），重复确认或过期 409 `40902` |
| POST | `/api/exports/{id}/cancel` | 无 | 仅 `PENDING_CONFIRM` 可撤销，否则 409 `40902` |
| GET | `/api/exports` | 无 | 本人最近 50 条导出请求 |

### 个人资料库

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/library/files` | 我上传的文件（file_asset.uploader_id=本人） |
| GET | `/api/library/shared` | 共享给我（有效 document_acl + 待接收/已接收 document_distribution 合并） |
| GET | `/api/library/distributions` | 我发起的下发 |
| GET | `/api/library/assistant-outputs` | 我的助手产出（assistant_result） |

### 顶级管理（`/api/console/**`，仅 `top:console`）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET/POST/PUT/DELETE | `/api/console/categories`、`/api/console/categories/{id}` | 分类树维护；同级重名/被文档或有子分类引用时 409 `40903` |
| GET/POST/DELETE | `/api/console/tags`、`/api/console/tags/{id}` | 标签维护；重名 409 `40903` |
| POST | `/api/console/documents/{id}/tags` | `{tagIds:[...]}` 全量替换文档标签 |
| GET | `/api/console/eval/dataset` | `{total, holdout, frozen, runs}` |
| POST | `/api/console/eval/holdout/freeze` | `{ratio?}` 默认 0.2（范围 0.05-0.5），冻结 `ceil(total*ratio)` 条未冻结样本，`is_holdout=1, frozen=1` |
| POST | `/api/console/eval/holdout/unfreeze` | 清除全部冻结标记 |

冻结样本不参与 `EvalService.loadSamples(false)` 常规调参跑批，仅在 `holdoutOnly=true` 时使用。

### TaskOverdue 事件与断点续跑口径

`TaskOverdueEvent` 由 `TaskOverdueService.scan()` 定时（每 10 分钟）或 `POST /api/tasks/overdue/scan`（需 `task:write`）触发，扫描逾期未回执且 `overdue_notified=0` 的分派并发布事件，`NotificationEventListener` 写入 `TASK_OVERDUE` 通知。

流水线断点续跑已由 F6.1 实现（见第 17 章）：各步中间产物写入 `pipeline_checkpoint`，中断后可按已完成步骤续跑。

F6 错误码：`400 40001`（参数非法）、`403 40304`（越权查看名片或访问控制台）、`404 40403`（资源不属于本人）、`409 40902`（导出状态冲突）、`409 40903`（分类/标签重名或存在引用）。

## 17. 流水线断点续跑（F6.1）

新增迁移 `V11__f61_pipeline_checkpoint.sql`，仅新建一张表 `pipeline_checkpoint`：

| 列 | 类型 | 说明 |
| --- | --- | --- |
| `task_id` | `BIGINT NOT NULL PRIMARY KEY` | 引用 `process_task.id`，每个 FULL_PIPELINE 任务一行 |
| `payload_json` | `TEXT NOT NULL` | `PipelineCheckpoint` 的 JSON 快照 |
| `updated_at` | `DATETIME NOT NULL` | 最近一次写入时间 |

### checkpoint 结构

`PipelineCheckpoint` 为可被 Jackson 反序列化的 record，顶层字段：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `dataRecordId` | `Long` | 数据记录 ID |
| `traceId` | `String` | 链路追踪 ID |
| `parsed` | `ParsedSnapshot` | `{dataRecordId, docType, normalizedText, sourceType}`，PARSE 输出 |
| `reconstructedText` | `String` | RECONSTRUCT 输出（VALIDATE 补救重试时同步覆盖） |
| `validate` | `ValidateSnapshot` | `{errors, issues}`，issues 为 `com.worknexus.domain.agent.Issue` 列表，VALIDATE 输出 |
| `classification` | `ClassifySnapshot` | `{categoryId, confidence}`，CLASSIFY 输出 |
| `validateRetries` | `int` | VALIDATE 补救重试已用次数，续跑沿用 |
| `completedSteps` | `List<String>` | 已完成步骤，取值 `PARSE/RECONSTRUCT/VALIDATE/CLASSIFY/ARCHIVE` |
| `lastError` | `String` | 最近一次错误（无则 null） |

每步 SUCCESS 后先写 `task_step` 与快照，再把输出与步骤标记写入 `pipeline_checkpoint` 并继续下一步；`save` 使用 `INSERT ... ON DUPLICATE KEY UPDATE payload_json = ?, updated_at = NOW()`，`load` 无记录返回 null。

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/pipeline/tasks/{taskId}/resume` | 续跑 FULL_PIPELINE 任务，返回 `{taskId, status, completedSteps}`。按 checkpoint 跳过已完成步骤，不重复调用 Stage；无 checkpoint 时按空快照从 PARSE 重跑同一 taskId。任务不存在或非 FULL_PIPELINE 返回 404 `40403`；状态为 `DONE/FAILED/MANUAL_REVIEW` 返回 409 `40902` |
| GET | `/api/pipeline/tasks/{taskId}/checkpoint` | 返回 `{taskId, status, completedSteps, pendingSteps}`；`pendingSteps` 为五步中尚未完成的步骤（按 PARSE/RECONSTRUCT/VALIDATE/CLASSIFY/ARCHIVE 顺序）。任务不存在返回 404 `40403` |
| GET | `/api/pipeline/tasks?limit=50` | 返回 `{items:[...]}`，每项含 `taskId, documentId, dataRecordId, status, traceId, startedAt, finishedAt, completedSteps`，按 `id DESC` 排序（limit 默认 50，范围 1-200）；`completedSteps` 从 `pipeline_checkpoint` 读取，无 checkpoint 返回空数组 |

### 状态迁移与幂等口径

- 状态迁移幂等保护：当前状态已等于目标状态时跳过 transition；当前状态落后多于一步时，按 `PENDING -> PARSING -> AGENT_RECONSTRUCTING -> VALIDATING -> CLASSIFYING -> ARCHIVED -> DONE` 的合法边逐步推进，避免 `IllegalTransitionException`。
- 事件不重复发布：`ReconstructFinishedEvent` 只在 RECONSTRUCT 新执行时发布，`ClassifiedEvent` 只在 CLASSIFY 新执行时发布；续跑复用已完成的 RECONSTRUCT/CLASSIFY 快照时不再次发布。
- ARCHIVE 幂等：进入 ARCHIVE 前先查询 `archive_record` 是否已存在该 `data_record_id`，已存在则跳过 `archiveStage.archive` 并直接把 `ARCHIVE` 标记为完成，保证同一 `data_record_id` 至多一条归档记录。
- VALIDATE 补救重试次数沿用 checkpoint 中的 `validateRetries`，每次重试后保存最新的 `reconstructedText`、`validate` 与 `validateRetries`；重试耗尽仍不通过时转人工复核并返回该 taskId。

错误码：404 `40403`（续跑/查询的任务不存在或不是 FULL_PIPELINE）、409 `40902`（任务已处于 DONE/FAILED/MANUAL_REVIEW 终态或人工复核态，不允许续跑）。


## 18. 任务项智能拆解（R6-1）

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/tasks/task-books/draft-items` | 入参 `{text}`，返回 `{items:[{title, description, dueHint}]}`，不落库、不写审计 |

### 规则

- `text` 为空或全空白返回 400 `40001`「请输入要拆解的文字」；长度超过 2000 字符返回 400 `40001`「文字长度不能超过 2000 字」。
- 默认桩实现（`LLM_PROVIDER=stub`）：按换行、`；`、`;` 切段，去掉行首编号与项目符号，`title` 取前 40 个字符，`description` 为该段原文，`dueHint` 取第一个「X月X日」或「今天/明天/后天/本周X/下周X/本月底/月底」提示，无则 null；最多 50 条；没有可用条目时返回 400 `40001`「没有识别到可用的任务项」。
- 真实模型（`LLM_PROVIDER=http`）：用 `model-small` 输出 `{items:[{title,description,dueHint}]}`，请求异常、解析失败或结果为空时自动回退桩结果。
- 前端任务书模板面板的「智能拆解」按钮调用该接口，草稿可编辑、可删除，点「应用到任务项」把草稿写回模板的 `itemsJson`（`description` 追加「（建议截止：X）」），之后照原流程创建模板与任务书。


## 19. RAG 知识问答（R6-2）

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/assistant/rag/ask` | 入参 `{question}`，返回 `{answer, citations, filteredOut, traceId}`；不创建或写入助手会话 |

`citations` 每项为 `{documentId, title, docType, score, source}`（`source` 为 `VECTOR` 或 `LEXICAL`）。

### 规则

- `question` 为空或全空白返回 400 `40001`「提问内容不能为空」；去空白后超过 2000 字符返回 400 `40001`「提问内容长度不能超过 2000 个字符」；未登录返回 401。
- 检索与权限过滤复用 `AssistantService.retrieve`：向量召回最多 8 条（`VECTOR_PROVIDER=stub` 时为空），关键词按标题/类型/编号召回最多 20 条；合并后按分数排序，逐条经 `canView` 校验（顶级账户全部可见；上传者本人；`document_acl` 中未过期的 ACTIVE 授权；查看人部门子树包含文档所属部门），最多保留 5 条引用，被过滤掉的条数记入 `filteredOut`。
- 回答生成：`ModelGateway.answerWithCitations(question, contexts)`；默认桩把每条语境截断到 80 字符并逐行标 `[编号]`，无命中时回答「没有找到你有权限查看的相关资料。」；`LLM_PROVIDER=http` 时用 `model-large` 要求返回 `{answer, cited}`，异常或空回答回退桩结果。
- 每次问答写一条审计：`action='ASSISTANT_RAG_ASK'`、`target_type='ASSISTANT_RAG'`、`target_id` 与 `operator_id` 为提问人、`data_scope='SELF'`、`purpose` 为问题前 120 字符。
- 前端助手页输入区有「处理资料 / 查资料」模式切换；「查资料」模式下主按钮调用该接口并在下方展示回答与引用卡片。


## 20. 网关缓存与限流（R6-3）

### 配置（worknexus.gateway.*）

| 配置项 | 默认 | 说明 |
| --- | --- | --- |
| `worknexus.gateway.cache.enabled` | `true` | 是否开启只读接口响应缓存 |
| `worknexus.gateway.cache.ttl-ms` | `5000` | 缓存存活毫秒数 |
| `worknexus.gateway.rate-limit.enabled` | `true` | 是否开启限流 |
| `worknexus.gateway.rate-limit.login-per-minute` | `10` | `POST /api/auth/login` 每分钟每键额度 |
| `worknexus.gateway.rate-limit.default-per-minute` | `60` | 其它被限流写接口每分钟每键额度 |

环境变量覆盖：`GATEWAY_CACHE_ENABLED`、`GATEWAY_CACHE_TTL_MS`、`GATEWAY_RATE_LIMIT_ENABLED`、`GATEWAY_RATE_LIMIT_LOGIN_PER_MINUTE`、`GATEWAY_RATE_LIMIT_DEFAULT_PER_MINUTE`。

### 过滤器顺序

`TraceIdFilter`（Ordered.HIGHEST_PRECEDENCE + 10） -> `AuthFilter`（+20） -> `RateLimitFilter`（+30） -> `ResponseCacheFilter`（+40）。缓存与限流都在鉴权之后执行，不会绕过登录或权限校验。

### 响应缓存

- 只缓存 GET 且路径精确为 `/api/metrics/efficiency`、`/api/console/summary`、`/api/forum/topics` 的 200 JSON 响应；缓存键包含当前用户（`user:<id>` 或 `anon`）与完整查询串，避免跨用户、跨权限泄露。
- 命中时响应头 `X-Cache: HIT` 并直接返回缓存内容；未命中时响应头 `X-Cache: MISS` 并回写过滤链结果。
- 任意非 GET 请求会清空整张缓存，保证写后读到新数据；缓存条目在 TTL 到期后失效，map 超过 2000 条时顺带清理过期条目。

### 限流

- 只对 POST 生效：`/api/auth/login` 用登录额度；`/api/assistant/**` 前缀与 `/api/files/upload` 用默认额度；其它路径不限流。
- 键：已认证用户 `user:<userId>`；未认证时取 `X-Forwarded-For` 第一段（没有则 `remoteAddr`），形如 `ip:<addr>`；本机回环地址同样计数，不做豁免。
- 内存令牌桶：容量等于每分钟额度，按 `capacity / 60` 每秒补充；拒绝时返回 HTTP 429、`Retry-After`（整数秒）、响应体 `{"code":"42901","message":"操作过于频繁，请稍后再试"}`，并累加指标 `worknexus_ratelimit_rejected_total{path="login"|"default"}`。
- 前端 `api/client.js` 对 429 统一提示「操作过于频繁，请稍后再试」；告警规则见 `monitoring/alerts.yml` 的 `HighRateLimitRejection`（5 分钟内拒绝速率超过 0.5/秒持续 2 分钟触发）。

### 测试隔离

`worknexus-api/src/test/resources/application.properties` 在测试环境关闭限流与缓存（`worknexus.gateway.rate-limit.enabled=false`、`worknexus.gateway.cache.enabled=false`），`GatewayIntegrationTest` 用 `@SpringBootTest(properties=...)` 显式开启，避免其它集成测试的多次登录触发限流或读到缓存旧值。


## 21. 自然语言查询 DSL（R6-4）

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/query/nl` | 入参 `{question}`，返回 `{dsl, columns, rows, rowCount, traceId}`；未登录 401，问题为空 400 `40001`，超 500 字 400 `40001` |

### DSL 结构

`dsl` 为 `{entity, metric, field, filters:[{field, op, value}], groupBy:[]}`：
- `entity`：`DOCUMENT` 或 `TASK`；
- `metric`：`COUNT` 或 `SUM`（`SUM` 只允许 `DOCUMENT` 且 `field=amount`）；
- `filters` 字段白名单：`doc_type`、`status`、`category_id`、`amount`、`created_at`、`due_at`、`assignee_id`；`op` 仅 `eq`/`gte`/`lte`；最多 10 条；
- `groupBy` 白名单：`doc_type`、`category_id`、`status`、`assignee_id`（DOCUMENT 不支持 `status`/`assignee_id`，TASK 不支持 `doc_type`/`category_id`）。

### 翻译与执行

- 翻译：`ModelGateway.translateQuery(question, today)`。桩按关键词规则：含「任务/待办」走 `TASK`；`DOCUMENT` 含「总金额/金额合计/总额/金额」走 `SUM amount`；含「周报/报销单/合同/发票/验收单」加 `doc_type eq`，含「已归档/归档」「失败」加状态；`TASK` 含「未完成/待办」「进行中」「已完成」「阻塞」加 `status eq`；含「本月/上月」按当天所在月加日期范围（文档用 `created_at`，任务用 `due_at`）；含「各类型/按类型/按分类/按状态/按人」设置 `groupBy`。真实模型用 `model-small` 输出 JSON DSL，异常或空实体回退桩结果；结果仍必须通过服务端校验。
- 执行：`QueryNlService` 校验 DSL 后拼参数化 SQL（所有筛选值用 `?` 绑定），强制附加数据范围：`DOCUMENT` 非顶级只能看 `biz_dept_id` 在本人部门子树内、或 `file_asset.uploader_id` 为本人、或存在 `document_acl` 中未过期 ACTIVE 授权；`TASK` 非顶级只能统计 `assignee_id` 为本人。金额取 `data_record.payload` 的 `$.amount`（`is_latest=1` 且存在该键）。
- 返回：`columns` 固定 `["label","value"]`；不分组时单行 `label="合计"`；分组时按 `value DESC, label ASC` 排序，空标签文档显示「未分类」、任务显示「未分配」。
- 审计：每次成功查询写 `NL_QUERY_RUN`（`target_type=NL_QUERY`、`target_id` 与 `operator_id` 为查询人、`data_scope=SELF`、`purpose` 为问题前 120 字）。
- 前端：总览页「一句话查数」卡片调用该接口，展示分组/数值表格与可展开的解析结果。


## 22. OCR 与表格还原（R6-5）

### OCR 边车接口（`ocr/ocr_service.py`，监听 8866）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/health` | 返回 `{"status":"UP"}` |
| POST | `/ocr` | 入参 JSON `{"imageBase64":"<base64>","mime":"image/png"}`；返回 `{"text":"...","lines":["..."],"tables":[["单元格1","单元格2"]]}` |

- 识别：RapidOCR（`rapidocr-onnxruntime`，内置 PP-OCR 中文模型，懒加载单例），score < 0.5 的条目丢弃；识别框 4 点坐标取 min/max 得 left/right/top/bottom。
- 行归并：同一行判定为 `abs(中心y - 行中心y) <= max(y_tolerance, 0.5 * 行高)`（默认 `y_tolerance=6.0`），行内按 `left` 升序；`lines` 为每行以单空格连接，`text` 为 `lines` 按换行连接；`tables` 为单元格数 >= 2 的行组成的字符串列表。
- 错误：请求体非法、缺 `imageBase64` 或 base64/图片解码失败返回 400 `{"error":"..."}`；识别异常返回 500 `{"error":"ocr failed"}`，日志不打印图片内容。

### 后端配置（`worknexus.ocr.*`）

| 配置项 | 默认 | 说明 |
| --- | --- | --- |
| `worknexus.ocr.provider` | `stub` | `stub` 离线桩（永远返回空结果）或 `http` 调用边车 |
| `worknexus.ocr.endpoint` | `http://localhost:8866` | OCR 边车地址（compose 内 app 为 `http://ocr:8866`） |
| `worknexus.ocr.timeout-ms` | `15000` | 连接与读取超时毫秒数 |

环境变量覆盖：`OCR_PROVIDER`、`OCR_ENDPOINT`、`OCR_TIMEOUT_MS`。`HttpOcrProvider` 在任何 HTTP 非 2xx、网络异常或响应解析失败时记录简短 WARN 并返回 `OcrResult.empty()`，不阻断流水线。

### PARSE 阶段写入口径（`ParseStage`）

- 仅当 `data_record.document_id` 对应的 `file_asset.mime` 以 `image/` 开头、`object_key` 非空且当前 `payload` 没有 `ocrText` 键（解析失败或缺失都算没有）时，读取对象字节调用 `OcrProvider.recognize`。
- 识别结果 `text` 非空白时：把原 payload 解析为 JSON 对象（解析失败则新建空对象），写入 `ocrText`（识别全文），`tables` 非空时写入 `tableRows`；`UPDATE data_record SET payload = ? WHERE id = ?`，并以新 payload 作为 `normalizedText`。
- `docType` 仍取原 payload 的 `doc_type`，取不到回退 `schema_code`；非图片、OCR 为空或异常时行为与原先一致。

### `ocr_region` 工具

- 无 `imageBase64` 参数：保持原返回 `{"tool":"ocr_region","region":"FULL_PAGE","status":"OK"}`。
- 含 `imageBase64` 且 `OcrProvider` 可用：base64 解码后调用 `recognize`，有文字返回 `{"tool":"ocr_region","status":"OK","text":"..."}`；空结果、解码失败或异常返回 `{"tool":"ocr_region","status":"EMPTY","text":""}`。
