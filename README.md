# 知枢（WorkNexus）

知枢（WorkNexus）是一个面向企业的智能协同与文档自动化平台：把文档导入、规则/模型/Agent 三级流水线分类归档、低置信人工复核、任务书下发与回执、文档受控下发与撤销串成一条可审计的闭环。

## 六模块与依赖方向

| 模块 | 职责 | 依赖 |
| --- | --- | --- |
| `worknexus-common` | 通用基础：traceId 上下文、业务拒绝异常等 | 无 |
| `worknexus-domain` | 领域模型与规则：RBAC 组织/角色树与数据范围、任务状态机、导入契约、Agent 计划模型 | `common` |
| `worknexus-infra` | 基础设施：JdbcTemplate 仓储、Flyway 迁移、CEO/角色种子初始化 | `common`、`domain` |
| `worknexus-pipeline` | 核心业务：解析/重建/校验/分类/归档流水线、Agent Runtime 与工具、人工复核、任务书、文档下发与 ACL、会话、审计、指标 | `domain`、`infra` |
| `worknexus-eval` | 评测跑批：保真度计算、六项指标与回归阻断 | `pipeline` |
| `worknexus-api` | 入口与装配：REST Controller、WebSocket、MCP Server、全局异常处理与 traceId 过滤器 | `common`、`domain`、`infra`、`pipeline`、`eval` |

依赖方向（只允许箭头方向依赖）：

```text
worknexus-api ──> worknexus-eval ──> worknexus-pipeline ──> worknexus-infra ──> worknexus-domain ──> worknexus-common
      │                                   │                       │
      └───────────────────────────────────┴───────────────────────┴──> common / domain / infra
```

## 技术栈

- Spring Boot 4.2.0（Java 25）
- MySQL 8.4
- Flyway（`V1__init.sql` 至 `V11__f61_pipeline_checkpoint.sql`，共 11 次迁移，含唯一顶级约束、论坛、助手、导出与流水线检查点）
- Spring `JdbcTemplate`
- Spring WebSocket（`/ws/notify`）
- MCP Server（JSON-RPC 2.0 子集，`POST /mcp`）
- 向量检索：Qdrant v1.20.2 + 本地 BGE-small-zh（512 维）
- Maven 多模块构建
- 前端控制台：Vue 3.5 + Vite 6 + vue-router 4（JavaScript，`<script setup>`，不引重量级 UI 库）

## 快速开始

### A. 本地运行

```bash
# 1. 准备环境变量（填入本地数据库等配置；不要把真实口令提交到仓库）
cp .env.example .env

# 2. 打包（跳过测试）
bash mvn-local.sh -pl worknexus-api -am package -DskipTests

# 3. 启动应用（默认端口 8080；.env 中 DB_URL 指向本地 MySQL，按实际端口调整）
cd worknexus-api && bash ../mvn-local.sh spring-boot:run
```

启动后应用监听 `http://localhost:8080`。`mvn-local.sh` 会自动加载仓库根 `.env`，应用也会通过 `spring.config.import` 读取 `.env`。

### B. 容器运行

```bash
# 先在 .env 中设置 MYSQL_ROOT_PASSWORD 与 GRAFANA_ADMIN_PASSWORD（docker-compose.yml 强制要求这两个变量）
docker compose up -d --build
```

compose 启动七个服务：

| 服务 | 端口映射 |
| --- | --- |
| `app` | `8081:8080`（容器内 8080，宿主机 8081） |
| `ocr` | `8866:8866`（RapidOCR 边车） |
| `mysql` | `3307:3306` |
| `minio` | `9000:9000`、`9001:9001` |
| `qdrant` | `6333:6333`、`6334:6334` |
| `prometheus` | `9090:9090` |
| `grafana` | `3000:3000` |

注意：compose 需要 `.env` 中的 `MYSQL_ROOT_PASSWORD` 与 `GRAFANA_ADMIN_PASSWORD`（缺失会直接报错退出）；`app` 会使用前者作为数据库口令。容器内应用地址为 `http://localhost:8081`。`app:8081` 默认使用 compose 内的 MinIO 对象存储。`VECTOR_PROVIDER` 默认 `stub`，现有 compose 演示不依赖 Qdrant；需要向量检索时设置 `VECTOR_PROVIDER=qdrant`。模型权重由镜像 slim 阶段从 fat jar 解出并随 `model-data` 卷挂到 `/app/models`，应用通过 `VECTOR_MODEL_PATH=/app/models/bge-small-zh` 从外挂目录加载（容器内 `/app/models/bge-small-zh` 缺少文件时入口脚本会从镜像内 `/app/models-baked` 复制）。

### C. OCR 边车（`ocr/`）

`ocr/` 是本地 RapidOCR 边车服务（Flask，`POST /ocr` 识别图片文字并按识别框重建表格行，`GET /health` 返回 `{"status":"UP"}`）。后端 `worknexus.ocr.provider` 默认 `stub`（离线桩，不改变既有行为）；设为 `http` 时 PARSE 阶段会对图片/扫描件调用边车，把 `ocrText` 与 `tableRows` 写回 `data_record.payload`。

```bash
# 仅启动/重建 OCR 边车
docker compose -p worknexus up -d --build ocr

# 本地 Java 联调（应用不在 compose 内时）
# OCR_PROVIDER=http OCR_ENDPOINT=http://localhost:8866 bash mvn-local.sh spring-boot:run
```

健康检查地址：`http://localhost:8866/health`。

### D. 前端控制台（`frontend/`）

浏览器控制台把后端能力做成可操作页面：Vue 3.5 + Vite 6 + vue-router 4，JavaScript `<script setup>`，不引重量级 UI 库；表单与表格组件用 CSS 变量落地 StyleKit `corporate-clean` 色板，骨架为 `dashboard-layout`（深色侧栏 + 顶栏 + 健康状态）。Vite 开发服务器把 `/api`、`/mcp`、`/actuator`、`/ws` 代理到后端，默认 `http://localhost:18090`，可用 `WORKNEXUS_BACKEND_URL` 覆盖。

```bash
# 1. 安装依赖（Node 24 开发验证；node_modules 与 dist 不入仓）
cd frontend && npm install

# 2. 启动开发服务器（默认 http://localhost:5173，代理到 http://localhost:18090）
npm run dev -- --port 5173

# 后端不在 18090 时指定代理目标（例如本地 8080 或 compose 的 8081）
WORKNEXUS_BACKEND_URL=http://localhost:8080 npm run dev -- --port 5173

# 3. 生产构建（产物在 frontend/dist/，已被 gitignore）
npm run build
```

页面与路由：

| 路由 | 页面 | 主要能力 |
| --- | --- | --- |
| `/welcome` | 首次展示 | 未初始化时展示系统功能并引导创建唯一顶级账户；已初始化后作为功能总览入口 |
| `/bootstrap` | 创建顶级账户 | 空库一次性创建唯一顶级账户并自动登录 |
| `/login` | 登录 | 用户名 + 口令登录；`AUTH_ENABLED=false` 时可演示模式进入 |
| `/` | 总览 | KPI、后端健康状态、助手直达输入框、与我有关的待确认结果与未读通知 |
| `/assistant-hub` | 智能体助手 | 会话与对话、拖拽上传、步骤与快照正文、采纳/改判/驳回 |
| `/feed` | 动态 | 论坛话题与发帖、关键词检索、点赞、评论 @ 同事 |
| `/inbox` | 通知 | 未读角标、单条已读、全部已读 |
| `/chat` | 会话 | 会话消息与 WebSocket 实时推送 |
| `/library` | 我的资料 | 我的文件、共享给我、我发起的下发、助手产出与导出二次确认 |
| `/my-tasks` | 我的任务 | 待开始/进行中/已完成/已逾期统计、逾期筛选、进度与回执 |
| `/me` | 个人中心 | 个人资料、完整手机号查看留痕、谁看过我的信息；仅 TOP 可见分类/标签/冻结保留集维护 |
| `/pipeline` | 流水线断点续跑 | 任务列表与五步进度芯片、检查点查看、从断点继续 |
| `/tasks` | 任务书管理 | 模板与任务书创建、发布、汇总与周报下载 |
| `/console` | 顶级控制台（仅 TOP） | 概览、账号分发与启停、审批记录、审计日志 |

鉴权与错误处理：

- 登录成功后令牌存 `localStorage` 并随请求带 `Authorization: Bearer`，`GET /api/auth/me` 加载当前用户；收到 401 清除令牌并跳回 `/login`。
- 页面错误统一解析后端 `{code, message}` 并常驻错误条（如 `40302`、`40303`、`40304`）；网络不可用提示检查后端服务；写操作提交中禁用按钮防重复。
- `AUTH_ENABLED=false` 的演示模式不发令牌，适合离线预览与本地联调。

### 监控与登录

- Prometheus：`http://localhost:9090`，每 15s 抓取 `app:8080/actuator/prometheus`，加载 `monitoring/alerts.yml`（`WorknexusDown`、`HighHttp5xxRate`、`HighP95Latency`）。
- Grafana：`http://localhost:3000`，自动配置 Prometheus 数据源与 `WorkNexus` 看板（请求速率、P95 延迟、JVM 堆、up）；账号 `admin`，口令来自 `.env` 的 `GRAFANA_ADMIN_PASSWORD`，仓库不保存真实口令。
- 应用登录：在 `.env` 设置 `AUTH_ENABLED=true` 后，`POST /api/auth/login` 使用 `.env` 中的 `AUTH_BOOTSTRAP_PASSWORD`（仅开发便利，启动写入哈希）或其他已配置口令登录，换取 Bearer 令牌；口令只写在本机 `.env`，不写入仓库。

## 环境变量

| 变量名 | 含义 | 值 |
| --- | --- | --- |
| `MYSQL_ROOT_PASSWORD` | compose 中 MySQL root 口令（`app` 也用它连接数据库） | |
| `DB_URL` | JDBC 连接串 | |
| `DB_USER` | 数据库用户名 | |
| `DB_PASSWORD` | 数据库口令（演示脚本未显式设置时会从 `.env` 读取） | |
| `LLM_PROVIDER` | 模型网关实现：`stub`（离线默认）或 `http` | |
| `LLM_BASE_URL` | 模型网关 HTTP 地址（`http` 模式使用） | |
| `LLM_API_KEY` | 模型网关密钥（`http` 模式使用） | |
| `LLM_MODEL_LARGE` | 大模型名称 | |
| `LLM_MODEL_SMALL` | 小模型名称 | |
| `MINIO_ROOT_USER` | MinIO 用户名 | |
| `MINIO_ROOT_PASSWORD` | MinIO 口令 | |
| `VECTOR_PROVIDER` | 向量服务实现：`stub`（离线默认）或 `qdrant` | |
| `QDRANT_URL` | Qdrant REST 地址（compose 内为 `http://qdrant:6333`，本机默认 `http://localhost:6333`） | |
| `AUTH_ENABLED` | 是否启用登录鉴权与 RBAC（默认 `false`，离线测试与 demo 零改动） | |
| `AUTH_SECRET` | 令牌 HMAC-SHA256 签名密钥（启用且为空时启动生成进程内随机密钥并打 WARN） | |
| `AUTH_BOOTSTRAP_PASSWORD` | 仅开发便利：非空时启动为 `password_hash IS NULL` 的 ACTIVE 用户写入该口令哈希，勿写入仓库 | |
| `VECTOR_MODEL_PATH` | 外挂 BGE-small-zh 权重目录（含 `bge-small-zh.onnx` 与 `bge-small-zh-tokenizer.json`）；为空或文件缺失时回退内置 classpath 模型 | |
| `OCR_PROVIDER` | OCR 实现：`stub`（离线默认）或 `http`（调用 OCR 边车；compose 内 app 默认 `http`） | |
| `OCR_ENDPOINT` | OCR 边车地址（本机默认 `http://localhost:8866`，compose 内为 `http://ocr:8866`） | |
| `OCR_TIMEOUT_MS` | OCR 请求超时毫秒数（默认 `15000`） | |
| `GRAFANA_ADMIN_PASSWORD` | compose 中 Grafana `admin` 口令（必填，来自本机 `.env`） | |

### 登录鉴权与 RBAC（W9-1）

- 默认 `AUTH_ENABLED=false`，登录鉴权与 RBAC 过滤器直接放行，既有测试与演示脚本零改动。
- 设置 `AUTH_ENABLED=true` 后：`POST /api/auth/login`（`{username, password}`）校验 PBKDF2 口令并签发 HMAC-SHA256 令牌；`GET /api/auth/me` 需 `Authorization: Bearer <token>`；其余 `/api/**` 按角色权限映射鉴权（`/actuator/**`、`/mcp` 放行）。
- 口令哈希使用 JDK `PBKDF2WithHmacSHA256`，格式 `pbkdf2_sha256$iterations$saltB64$hashB64`，仓库不保存任何口令或哈希值；`V5__user_password_hash.sql` 仅新增 `user.password_hash` 列。
- 权限来源 `user_role -> role -> role_permission`，支持 `role.parent_id` 继承并在链上尊重 `grant_type=DENIED`。

## 四条演示主线

`scripts/demo.sh` 覆盖四条主线，并在结束时打印 `DEMO OK`：

1. **导入 -> 流水线 -> 归档**：上传文本/图片 -> 预签名 URL 真实下载并逐字节比对 -> `POST /api/imports` -> `POST /api/pipeline/full` -> 读回 `RECONSTRUCT` 快照 -> SSE 进度 -> 审计日志查询。
2. **低置信 -> 人工确认**：导入未知类型文档 -> `POST /api/pipeline/classify-smart` 触发 `needHuman` -> 查询待复核队列 -> 提交人工改判并回流评测集。
   - 主线 2B 展示 Agent EXCEPTION 补救 + agent_run/agent_step 证据：导入非法 `doc_type` 样本触发校验失败与 Agent 重试，并读回 `VALIDATE` 快照。
3. **任务书 -> 分发 -> 回执**：创建模板与任务书 -> 发布（按人）-> 提交回执 -> 更新进度 -> 查看汇总与周报。
4. **下发 -> 确认 -> 只读查看 -> 撤销**：下发并生成副本 -> 接收 -> 只读查看（200）-> 撤销 -> 再查看（403）-> 反向下发（403 + 40303）-> 到期分享回收（`POST /api/documents/acl/expire` 打印 `expiredCount`，回收后查看 403）-> 审计日志。

运行方式：

```bash
# 默认连接 http://localhost:8080，MySQL 容器 worknexus-mysql，并从 .env 读取 DB_PASSWORD
bash scripts/demo.sh

# 常用覆盖项
BASE_URL=http://localhost:8081 bash scripts/demo.sh
DEMO_SKIP_FIXTURE=1 bash scripts/demo.sh
DB_CONTAINER=my-mysql DB_PASSWORD='***' bash scripts/demo.sh
```

说明：

- 脚本会先执行 `scripts/demo-fixture.sql` 幂等插入演示数据（不删除已有数据）；设置 `DEMO_SKIP_FIXTURE=1` 可跳过。
- 脚本依赖 `curl`、`python`（或 `python3`）与 `docker exec` 访问 MySQL。
- 每条主线打印请求与结果摘要；HTTP 状态不符合预期时会打印响应体并以非零状态退出。

### ACL 到期定时回收

应用启用 `@EnableScheduling`，由 `AclExpiryService` 按 `acl.expiry.scan-ms`（默认 `60000` 毫秒，`acl.expiry.enabled` 默认 `true`）扫描 `document_acl`：把 `status='ACTIVE'` 且 `expires_at <= NOW()` 的记录批量置为 `EXPIRED` 并写 `revoked_at`，同时为每条记录写 `action='ACL_EXPIRE'` 审计。也可调用 `POST /api/documents/acl/expire` 手动触发，返回 `{"expiredCount": n}`；`GET /api/documents/{id}/view` 的查询时判过期仍保留为双保险。

### 向量检索与经验库（W8-2）

- **Embedding 模型**：`BAAI/bge-small-zh-v1.5`（中文优化，512 维，向量由模型默认输出归一化），以 `dev.langchain4j:langchain4j-embeddings-bge-small-zh:1.9.0-beta16` 形式从 Maven Central 下载到本机 `~/.m2`（jar 约 56MB，内含 ONNX 权重与 tokenizer），许可证 **Apache-2.0**；运行时从 classpath 加载模型，不访问外网（本机 Hugging Face 直连不可用，因此不走在线下载）。
- **产物体积**：该依赖及其 ONNX/tokenizer 传递依赖会打入 `worknexus-api` fat jar；实测 fat jar 从约 49MB 增至约 211MB（增加约 162MB），部署时需预留镜像体积。
- **模型权重外挂（W9-2）**：`Dockerfile` 的 `slim` 阶段用 `alpine:3` 从 fat jar 解出 `bge-small-zh.onnx` 与 `bge-small-zh-tokenizer.json` 到 `/out/models/bge-small-zh/`，并用 `zip -d` 删除约 53MB 的模型依赖 jar，再经 `layertools` 分层 `extract`；最终镜像按 `dependencies`、`spring-boot-loader`、`snapshot-dependencies`、`application` 分层 COPY，代码重建不重复推送模型依赖层。compose 中 app 设置 `VECTOR_MODEL_PATH=/app/models/bge-small-zh` 并挂载 `model-data:/app/models`；权重缺失时入口脚本从 `/app/models-baked/` 复制。`EmbeddingService` 读取 `worknexus.vector.model-path`（默认空）：非空且两个权重文件存在时使用 `ExternalBgeSmallZhEmbeddingModel`（`PoolingMode.CLS`、512 维），否则回退内置 `BgeSmallZhEmbeddingModel`，本地 `java -jar` 与离线测试行为不变。
- **配置**：`vector.provider`（`VECTOR_PROVIDER`，默认 `stub`）与 `vector.qdrant-url`（`QDRANT_URL`，默认 `http://localhost:6333`）；`stub` 下向量写入为空操作、检索返回空列表，不依赖 Qdrant。`qdrant` 时自动确保集合 `worknexus`（512 维 Cosine），`POST /api/reviews/{id}/submit` 写经验库后索引经验案例，归档阶段索引文档 `normalizedText`，相似度阈值 0.35，HTTP 失败只告警不阻断主链路。
- **评测脚本**：`bash scripts/vector-eval.sh` 默认 `VECTOR_PROVIDER=qdrant`，需先起 Qdrant；对 `scripts/vector-eval-fixture.json` 的 10 条标注样本建立索引并查询 top-3，输出 `recall@3`，>= 0.6 输出 `PASS`，结果只写临时目录不落仓库；Qdrant 未启动时明确报错并非零退出。
- **看板演示数据脚本**：`bash scripts/demo-metrics-seed.sh` 往本地库写入 40 份「演示-」开头的文档与任务、188 条步骤、10 条复核、24 条 Agent 运行记录（固定 id 段 900001 起），让总览提效看板显示 40 个任务、80% 成功率、25% 复核率、62.5% Agent 闭环率、P95 381000ms 等数字；重复执行结果不变，`bash scripts/demo-metrics-seed.sh --reset` 只清理这批演示数据，不碰其他记录。

### 压测与 Prometheus 监控（W8-3）

- **业务看板 vs 运行时监控**：`GET /api/metrics/efficiency` 保持原样不变，从 MySQL 现算业务结果（任务总数、成功率、复核率、Agent 闭环率、Token/成本、任务 P95 耗时），用于业务汇报；`/actuator/prometheus` 暴露运行时监控指标（`http_server_requests_seconds` 直方图、`jvm_memory_used_bytes` 等 JVM/HTTP 指标），供 Prometheus 抓取与告警。两者分工：前者看业务结果，后者看运行时健康。
- **Actuator 端点**：`application.yml` 暴露 `health,metrics,prometheus`，所有指标带公共标签 `application=worknexus`；`http.server.requests` 开启 `percentiles-histogram`，`/actuator/prometheus` 中可查到 `http_server_requests_seconds_bucket`。
- **压测脚本**：`scripts/loadtest.sh` 以 `CONCURRENCY` 并发向 `POST /api/imports` 发送 `ROUNDS` 个合法导入请求，统计总请求数、成功数(2xx)、错误数、错误率、P50/P95/P99 延迟与吞吐，结果 JSON 只写入 `OUT_DIR`（默认 `${TMPDIR:-/tmp}`，scratch，不入仓），脚本自身不删除任何业务数据。

```bash
# 默认值：BASE_URL=http://localhost:8080 CONCURRENCY=20 ROUNDS=100 MAX_P95_MS= OUT_DIR=${TMPDIR:-/tmp}
BASE_URL=http://localhost:8080 CONCURRENCY=20 ROUNDS=100 bash scripts/loadtest.sh

# 设置 P95 门槛（毫秒）：超过时脚本 exit 1
MAX_P95_MS=500 bash scripts/loadtest.sh

# 指定结果输出目录
OUT_DIR=/tmp/wn-loadtest bash scripts/loadtest.sh
```

退出码：`MAX_P95_MS` 非空且 P95 超过阈值时 exit 1；否则只要错误率 <= 1% 即 exit 0，否则 exit 1。

### 并发梯度压测与连接池调优（W9-3）

- **梯度压测**：`scripts/loadtest-matrix.sh` 复用 `scripts/loadtest.sh`，按 `LEVELS`（默认 `20 50 100`）逐个并发级别各跑一轮，每级请求数为 `ROUNDS_PER_LEVEL`（默认 `100`），向 `POST /api/imports` 发送固定 `workspaceId=1`、`operatorId=101` 的负载；输出每个级别结果 JSON 路径与 `P50/P95/P99/错误率/吞吐` 摘要，全部通过时最后打印一行 `MATRIX OK`。
- **运行方式**：`BASE_URL=http://localhost:8080 bash scripts/loadtest-matrix.sh`；可用 `LEVELS="20 50"`、`ROUNDS_PER_LEVEL=100`、`OUT_DIR=/tmp/wn-matrix` 覆盖。结果 JSON 只写入 `OUT_DIR`（未指定时为临时目录），不写入仓库。
- **连接池参数**：`application.yml` 的 `spring.datasource.hikari` 均可由环境变量覆盖，默认 `maximum-pool-size=30`、`minimum-idle=10`、`connection-timeout=10000ms`、`validation-timeout=5000ms`、`idle-timeout=600000ms`、`max-lifetime=1800000ms`、`leak-detection-threshold=0`（对应 `.env.example` 中 `DB_POOL_*` 占位键）；调优前后对比与瓶颈定位方法见 [`PERFORMANCE.md`](PERFORMANCE.md)。
- **监控入口**：压测期间在 `http://localhost:9090`（Prometheus）或 `http://localhost:3000`（Grafana）观察；应用侧指标入口为 `GET /actuator/prometheus`，其中 `hikaricp_connections_active`、`hikaricp_connections_pending`、`hikaricp_connections_max` 用于判断连接池是否打满。

Prometheus 抓取配置示例（`prometheus.yml`）：

```yaml
scrape_configs:
  - job_name: worknexus
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ['localhost:8080']
```

Grafana 可选：将 Prometheus 添加为数据源后，可导入 JVM (Micrometer) 或 Spring Boot 看板，按 `application="worknexus"`、`uri`、`status` 过滤 `http_server_requests_seconds_*` 与 `jvm_memory_used_bytes`。

## MCP `/mcp` 调用示例

```bash
# 1. initialize
curl -s -X POST http://localhost:8080/mcp \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}'

# 2. tools/list（返回 submit_import / query_documents / create_task_draft）
curl -s -X POST http://localhost:8080/mcp \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'

# 3. tools/call（示例：按关键字查询文档）
curl -s -X POST http://localhost:8080/mcp \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"query_documents","arguments":{"keyword":"Demo","limit":5}}}'
```

## 测试

```bash
bash mvn-local.sh test
```

集成测试基于 Spring Boot 测试上下文与 MySQL 数据库运行（需先配置 `.env`）。

## 目录结构

```text
WorkNexus/
├── pom.xml                     # Maven 聚合工程
├── mvn-local.sh                # 本地 Maven 启动脚本（加载 .env）
├── Dockerfile                  # 应用镜像
├── docker-compose.yml          # app / ocr / mysql / minio / qdrant / prometheus / grafana 七服务
├── ocr/                        # RapidOCR 边车（Flask，8866）
│   ├── Dockerfile
│   ├── ocr_service.py          # /health 与 /ocr，行归并与表格行还原
│   ├── test_grouping.py        # unittest 纯函数单测
│   └── README.md
├── monitoring/
│   ├── prometheus.yml          # 抓取 app:8080/actuator/prometheus（15s）
│   ├── alerts.yml              # WorknexusDown / HighHttp5xxRate / HighP95Latency
│   └── grafana/
│       ├── provisioning/       # Prometheus 数据源与看板自动配置
│       └── dashboards/worknexus.json # 请求速率 / P95 延迟 / JVM 堆 / up
├── .env.example                # 环境变量样例（不含真实口令）
├── README.md                   # 本文件
├── API.md                      # 接口文档
├── DESIGN.md                   # 设计文档
├── DEVELOPMENT-WorkNexus.md    # 开发文档
├── scripts/
│   ├── demo.sh                 # 四条主线演示脚本
│   ├── demo-metrics-seed.sh    # 提效看板演示数据灌入与清理脚本
│   ├── demo-metrics-seed.sql   # 提效看板演示数据 SQL（固定 id 段，幂等）
│   ├── demo-fixture.sql        # 演示数据（幂等）
│   ├── vector-eval.sh          # 向量检索 recall@3 评测脚本
│   ├── vector-eval-fixture.json # 10 条标注样本
│   ├── loadtest.sh             # 导入接口压测脚本（结果只写临时目录）
│   └── loadtest-matrix.sh      # 并发梯度压测脚本（复用 loadtest.sh）
├── frontend/                   # 浏览器控制台（Vue 3 + Vite）
│   ├── vite.config.js          # dev 代理 /api、/mcp、/actuator、/ws -> WORKNEXUS_BACKEND_URL
│   └── src/
│       ├── api/                # 统一 API client（含 /mcp JSON-RPC）与各模块封装
│       ├── components/AppShell.vue # 侧栏导航、顶栏、后端健康状态
│       ├── router/             # 路由表与登录守卫
│       ├── stores/auth.js      # 令牌与当前用户状态
│       ├── styles/tokens.css   # 设计令牌 CSS 变量
│       └── views/              # 欢迎、引导、登录、总览、助手、动态、通知、会话、资料库、我的任务、个人中心、流水线、任务书、顶级控制台
├── worknexus-common/           # 通用基础
├── worknexus-domain/           # 领域模型与规则
├── worknexus-infra/            # 仓储、Flyway 迁移、初始化
├── worknexus-pipeline/         # 流水线、Agent、复核、任务、下发、会话、审计、指标
├── worknexus-eval/             # 评测跑批
└── worknexus-api/              # REST / WebSocket / MCP 入口
```

## 文档

- [`DEVELOPMENT-WorkNexus.md`](DEVELOPMENT-WorkNexus.md)：开发文档，包含口径说明、技术栈与工程环境、模块划分、完整 DDL、领域层与核心流程实现、Agent 与评测、接口契约、权限与安全、任务协同与会话、非功能、部署、开发顺序、测试策略、决策索引与术语表。
- [`DESIGN.md`](DESIGN.md)：设计文档，包含项目定位、可行性评估与裁剪、角色权限模型、领域模型与核心表、核心流程、AI 能力矩阵、接口设计、非功能设计、里程碑、扩展点、风险与应对，以及文档下发与分享补充设计。
- [`API.md`](API.md)：按控制器分组的接口说明与错误码表。
