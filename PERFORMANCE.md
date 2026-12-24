# WorkNexus 性能压测与调优报告（W9-3）

> 说明：本文件记录测试方法、环境、指标口径、瓶颈定位方法与调优参数；实测数据由 PM 在真实 MySQL 上执行压测后填入，本文档不预填、不编造任何数值。

## 1. 测试方法

- **被测接口**：`POST /api/imports`（导入创建，真实 MySQL 持久化，写入导入记录与流水线相关数据）。
- **压测脚本**：`scripts/loadtest-matrix.sh`，复用 `scripts/loadtest.sh`，对每个并发级别依次执行一轮压测。
- **并发梯度**：`LEVELS` 默认 `20 50 100`，每级请求数 `ROUNDS_PER_LEVEL` 默认 `100`，默认 `BASE_URL=http://localhost:8080`。
- **固定负载**：每个请求发送相同 JSON payload，字段与取值由 `scripts/loadtest.sh` 生成并固定如下：

  | 字段 | 值 |
  | --- | --- |
  | `workspaceId` | `1` |
  | `operatorId` | `101` |
  | `fileName` | `loadtest.txt` |
  | `mime` | `text/plain` |
  | `sizeBytes` | `64` |
  | `sourceType` | `UPLOAD_DOC` |
  | `importMode` | `FULL_PIPELINE` |
  | `payloadJson` | `"{\"doc_type\": \"loadtest\", \"amount\": 100}"`（JSON 字符串） |

- **执行命令**：

  ```bash
  # 默认梯度 20/50/100，每级 100 请求，结果 JSON 写入临时目录
  BASE_URL=http://localhost:8080 bash scripts/loadtest-matrix.sh

  # 调优后复测示例：指定输出目录与 P95 阈值（毫秒）
  BASE_URL=http://localhost:8080 LEVELS="20 50 100" ROUNDS_PER_LEVEL=100 OUT_DIR=/tmp/wn-matrix bash scripts/loadtest-matrix.sh
  ```

- **结果产物**：每个并发级别输出一份 JSON（路径形如 `<OUT_DIR>/level-<并发>/loadtest-<时间戳>.json`），终端打印各级 JSON 路径与摘要，全部级别通过时最后一行输出 `MATRIX OK`。JSON 只写入 `OUT_DIR`（未指定时为系统临时目录），不写入仓库。
- **通过判定**：单级错误率 `<= 1%`（设置了 `MAX_P95_MS` 时还要求 P95 不超过阈值）；任一级失败则脚本以非零状态退出并输出 `MATRIX FAIL`。

## 2. 测试环境

| 项目 | 版本 / 配置 |
| --- | --- |
| 数据库 | MySQL 8.4（真实实例，非 H2 / 非 mock） |
| 运行时 | Java 25 |
| 应用框架 | Spring Boot 4.2 |
| 连接池 | HikariCP（Spring Boot 默认集成） |
| 压测端 | `curl` + `xargs -P`，与 `scripts/loadtest.sh` 一致 |
| 监控 | Prometheus（`/actuator/prometheus`，15s 抓取）与 Grafana（compose 中 9090 / 3000 端口） |

> **压测机与 MySQL 宿主配置（2026-12-24 实测）**：压测机为本机 Windows 11，CPU `13th Gen Intel(R) Core(TM) i7-13700H`（14 物理核 / 20 逻辑处理器），物理内存 `16,961,822,720` 字节（约 15.80 GiB）；MySQL 8.4 运行在同一台机器的 Docker 容器 `worknexus-mysql-1`，未设置容器 CPU / 内存限额（`HostConfig.Memory=0`、`NanoCpus=0`，共享宿主资源），镜像 `mysql:8.4`。

**实测环境（2026-12-23）**：应用以本机 `java -jar`（端口 18090）运行；MySQL 8.4 为 compose 容器 `worknexus-mysql-1`（`max_connections=151`、`innodb_flush_log_at_trx_commit=1`、`innodb_buffer_pool_size=134217728`）；压测端为本机 `curl` + `xargs -P`。

## 3. 指标含义

| 指标 | 含义 | 来源字段 |
| --- | --- | --- |
| P50 / P95 / P99 | 请求端到端耗时（毫秒）的分位数，P95 表示 95% 请求耗时不超过该值，越接近尾部越能反映排队与锁等待 | JSON：`p50Ms` / `p95Ms` / `p99Ms` |
| 错误率 | 非 2xx（含超时/连接失败记为 `000`）请求占比（百分比） | JSON：`errorRatePercent`、`errorCount` / `totalRequests` |
| 吞吐 | 整轮压测的端到端请求速率（req/s，= 总请求数 / 实际墙钟耗时） | JSON：`throughputRps`、`wallSeconds` |
| Hikari active | 当前已被业务借出的连接数 | `/actuator/prometheus`：`hikaricp_connections_active{pool="HikariPool-1"}` |
| Hikari pending | 等待获取连接的线程数；持续 > 0 说明连接池不足或连接借出后长时间未归还 | `/actuator/prometheus`：`hikaricp_connections_pending{pool="HikariPool-1"}` |
| Hikari max / idle / timeout | 池上限、空闲连接数、获取连接超时次数 | `hikaricp_connections_max` / `hikaricp_connections_idle` / `hikaricp_connections_timeout_total` |

## 4. 瓶颈定位方法

### 4.1 连接池：`/actuator/prometheus`

```bash
curl -s http://localhost:8080/actuator/prometheus | grep -E '^hikaricp_connections_(active|pending|idle|max|timeout_total)'
```

> 注：具体 `pool` 标签值以实际暴露结果为准（Spring Boot 4.x 默认可能为 `HikariPool-1`），按实际输出过滤即可。

- `hikaricp_connections_active` 长时间贴近 `hikaricp_connections_max`，且 `hikaricp_connections_pending > 0`：连接池容量不足，需评估调大 `maximum-pool-size` 或缩短事务/连接持有时间。
- `hikaricp_connections_timeout_total` 递增：出现获取连接超时，结合 `connection-timeout` 与实际 SQL 耗时判断是池满还是慢 SQL 占用。
- `leak-detection-threshold` 设为正值（如 `10000`）时，连接借出超过阈值会打 WARN 堆栈，用于定位未归还连接。

### 4.2 数据库线程：`SHOW STATUS LIKE 'Threads_running'`

```sql
SHOW GLOBAL STATUS LIKE 'Threads_running';
SHOW GLOBAL STATUS LIKE 'Threads_connected';
```

- 压测期间多次采样 `Threads_running`：若持续接近 MySQL 可用连接数上限或远高于正常值，说明并发请求在数据库侧排队。
- `Threads_connected` 接近 `max_connections` 时，需同时核对应用连接池上限与 MySQL 连接上限，避免池总容量超过数据库承载。

### 4.3 事务与锁：`information_schema.innodb_trx`

```sql
SELECT trx_id, trx_state, trx_started, trx_mysql_thread_id, trx_rows_locked, trx_query
FROM information_schema.innodb_trx
ORDER BY trx_started;

SELECT * FROM performance_schema.data_lock_waits;
```

- `trx_state = 'LOCK WAIT'` 或 `trx_rows_locked` 偏大、长事务 `trx_started` 很早：说明存在行锁/间隙锁等待或事务过长。
- 结合 `trx_query` 定位具体 SQL 与业务步骤（如导入写入、流水线更新同一 workspace 记录），再决定缩短事务范围、调整隔离级别或补充索引。
- 若 `innodb_trx` 中存在大量等待而连接池 `active` 也被占满，常见根因是“事务持有连接时等待锁”，调大连接池只能缓解症状，需优先消除锁竞争。

## 5. 调优参数表（`spring.datasource.hikari`）

所有参数均可在 `.env` 或进程环境中以 `DB_POOL_*` 覆盖，未设置时使用 `application.yml` 默认值：

| 配置项 | 环境变量 | 默认值 | 含义 / 调优方向 |
| --- | --- | --- | --- |
| `maximum-pool-size` | `DB_POOL_MAX` | `30` | 池上限；需覆盖 50/100 并发时评估调大，同时确保 `应用实例数 x maximum-pool-size < MySQL max_connections` |
| `minimum-idle` | `DB_POOL_MIN_IDLE` | `10` | 最小空闲连接数，减少突发流量时的建连开销 |
| `connection-timeout` | `DB_POOL_CONNECTION_TIMEOUT_MS` | `10000` | 获取连接的最长等待（ms）；池满时超过该值抛超时异常 |
| `validation-timeout` | `DB_POOL_VALIDATION_TIMEOUT_MS` | `5000` | 连接有效性校验超时（ms） |
| `idle-timeout` | `DB_POOL_IDLE_TIMEOUT_MS` | `600000` | 空闲连接回收时间（ms） |
| `max-lifetime` | `DB_POOL_MAX_LIFETIME_MS` | `1800000` | 连接最大存活时间（ms），应小于 MySQL `wait_timeout` |
| `leak-detection-threshold` | `DB_POOL_LEAK_DETECTION_MS` | `0` | 连接泄漏检测阈值（ms），`0` 表示关闭；排查泄漏时可临时设为 `10000` |

## 6. 调优前后对比（2026-12-23 真实 MySQL 实测）

> 调优前为 Spring Boot Hikari 默认 `DB_POOL_MAX=10`；调优后为 W9-3 默认 `DB_POOL_MAX=30`，其余参数保持默认值。每级 100 请求的矩阵数据 + 400 请求 @100 并发的持续负载数据均来自真实执行。

### 6.1 调优前（`DB_POOL_MAX=10`，默认配置基线）

| 并发 | 总请求 | 错误率(%) | P50(ms) | P95(ms) | P99(ms) | 吞吐(req/s) | Hikari active 峰值 | Hikari pending 峰值 | 结果 JSON 路径 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 20 | 100 | 0.0 | 18.018 | 27.503 | 63.402 | 13.451 | 10.0 | 2.0 | `<TMPDIR>/w93-base/level-20/loadtest-20261223192342.json` |
| 50 | 100 | 0.0 | 16.315 | 25.652 | 34.221 | 13.279 | 10.0 | 2.0 | `<TMPDIR>/w93-base/level-50/loadtest-20261223192351.json` |
| 100 | 100 | 0.0 | 15.485 | 20.779 | 24.978 | 13.629 | 10.0 | 2.0 | `<TMPDIR>/w93-base/level-100/loadtest-20261223192401.json` |

持续负载（400 请求 / 100 并发）：P50=15.358ms、P95=**307.914ms**、P99=**1888.915ms**、吞吐 13.013 req/s、错误率 0%；采样期间 `hikaricp_connections_active` 峰值 10.0（贴近上限）、`pending` 峰值 2.0、`timeout_total`=0.0、`Threads_running` 峰值 6。

### 6.2 调优后（`DB_POOL_MAX=30`，W9-3 默认值）

调优变更说明：

- `DB_POOL_MAX=30`（原 Spring Boot 默认 10），`DB_POOL_MIN_IDLE=10`
- 其余参数保持默认：`connection-timeout=10000ms`、`validation-timeout=5000ms`、`idle-timeout=600000ms`、`max-lifetime=1800000ms`、`leak-detection-threshold=0`
- 未改动业务 Service/Controller、索引或事务范围

| 并发 | 总请求 | 错误率(%) | P50(ms) | P95(ms) | P99(ms) | 吞吐(req/s) | Hikari active 峰值 | Hikari pending 峰值 | 结果 JSON 路径 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 20 | 100 | 0.0 | 20.227 | 32.278 | 80.193 | 11.682 | 1.0 | 0.0 | `<TMPDIR>/w93-tuned/level-20/loadtest-20261223192633.json` |
| 50 | 100 | 0.0 | 16.979 | 28.156 | 77.930 | 12.906 | 1.0 | 0.0 | `<TMPDIR>/w93-tuned/level-50/loadtest-20261223192643.json` |
| 100 | 100 | 0.0 | 15.681 | 23.522 | 39.033 | 13.154 | 1.0 | 0.0 | `<TMPDIR>/w93-tuned/level-100/loadtest-20261223192652.json` |

持续负载（400 请求 / 100 并发）：P50=14.436ms、P95=**21.469ms**、P99=**63.678ms**、吞吐 13.529 req/s、错误率 0%；采样期间 `hikaricp_connections_active` 峰值 1.0、`pending`=0.0、`timeout_total`=0.0、`Threads_running` 峰值 3。

### 6.3 对比结论

- **P95 变化**：矩阵 100 并发下 20.779ms -> 23.522ms（短轮次波动，都在 25ms 内）；持续负载 400 请求 / 100 并发下 **307.914ms -> 21.469ms（下降约 93%）**，P99 **1888.915ms -> 63.678ms（下降约 97%）**。短轮次 100 请求不足以暴露池排队，持续负载才体现出连接池扩容对尾部延迟的决定性改善。
- **吞吐变化**：稳定在约 13.0-13.6 req/s，扩容连接池没有提升吞吐（持续负载 13.013 -> 13.529 req/s，约 +4%）。
- **错误率与超时**：两组均 0% 错误、`hikaricp_connections_timeout_total=0`；调优前短暂出现 `pending=2`，调优后始终为 0。
- **最终瓶颈定位**：**数据库提交开销，不是连接池容量，也不是行锁竞争**。依据：
  - 调优前池上限 10 被短时打满（active=10、pending=2），但 `Threads_running` 仅 2-6、`information_schema.innodb_trx` 无 `LOCK WAIT` 行，说明没有事务锁等待；
  - 每次 `POST /api/imports` 在一个事务内写 4 行（`file_asset`、`document`、`data_record`、`import_operation`），MySQL `innodb_flush_log_at_trx_commit=1` 每次提交都要 fsync，吞吐被钉在约 13.5 req/s（约 54 行/s）；
  - 继续调大 `DB_POOL_MAX` 只会增加排队上限，不会提高吞吐；真正要提升吞吐需减少每请求事务数、合并写入或调整 MySQL 持久化参数（需在数据安全与性能间权衡），本阶段不改业务事务语义。

