#!/usr/bin/env bash
# WorkNexus 提效看板演示数据脚本
# 用法：
#   bash scripts/demo-metrics-seed.sh            清理旧演示数据并重新灌入
#   bash scripts/demo-metrics-seed.sh --reset    只按固定 id 段清理旧演示数据，不插入
# 可选环境变量：
#   DB_CONTAINER        MySQL 容器名，默认 worknexus-mysql-1（compose 项目 worknexus）
#   DB_PASSWORD         MySQL root 口令；未设置时从仓库根 .env 的 DB_PASSWORD= 读取
#   BASE_URL            设置后额外调用 GET $BASE_URL/api/metrics/efficiency 并打印返回 JSON
set -euo pipefail

DB_CONTAINER="${DB_CONTAINER:-worknexus-mysql-1}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
SQL_FILE="$SCRIPT_DIR/demo-metrics-seed.sql"

# DB_PASSWORD 未显式设置时从仓库根 .env 读取
if [ -z "${DB_PASSWORD:-}" ]; then
  if [ -f "$REPO_ROOT/.env" ]; then
    DB_PASSWORD="$(grep '^DB_PASSWORD=' "$REPO_ROOT/.env" | head -n 1 | cut -d= -f2- | tr -d '\r' || true)"
  fi
fi
if [ -z "${DB_PASSWORD:-}" ]; then
  echo "错误：DB_PASSWORD 未设置，且无法从 $REPO_ROOT/.env 读取 DB_PASSWORD=" >&2
  exit 1
fi

RESET_ONLY=0
if [ "$#" -gt 1 ]; then
  echo "错误：只支持一个参数 --reset" >&2
  exit 1
elif [ "$#" -eq 1 ]; then
  if [ "$1" = "--reset" ]; then
    RESET_ONLY=1
  else
    echo "错误：未知参数 $1，用法：bash scripts/demo-metrics-seed.sh [--reset]" >&2
    exit 1
  fi
fi

if [ "$RESET_ONLY" -eq 1 ]; then
  echo "只清理演示数据（固定 id 段），不插入"
  {
    printf 'SET NAMES utf8mb4;\n'
    sed -n '/^-- \[CLEANUP-START\]$/,/^-- \[CLEANUP-END\]$/p' "$SQL_FILE"
  } | docker exec -i "$DB_CONTAINER" mysql -uroot -p"$DB_PASSWORD" worknexus 2>/dev/null
  echo "演示数据清理完成"
  exit 0
fi

echo "清理旧演示数据并写入新演示数据: scripts/demo-metrics-seed.sql"
docker exec -i "$DB_CONTAINER" mysql -uroot -p"$DB_PASSWORD" worknexus \
  < "$SQL_FILE" 2>/dev/null
echo "演示数据写入完成"

# 汇总指标，公式与 MetricsService.efficiency() 保持一致
SUMMARY_SQL="$(cat <<'SQL'
SET @n := (SELECT COUNT(*) FROM process_task WHERE started_at IS NOT NULL AND finished_at IS NOT NULL);
SET @pos := IF(@n = 0, -1, GREATEST(0, LEAST(CEIL(0.95 * @n) - 1, @n - 1)));
SELECT CONCAT_WS(' ',
  CONCAT('totalTasks=', (SELECT COUNT(*) FROM process_task)),
  CONCAT('successRate=', ROUND(IF((SELECT COUNT(*) FROM process_task) = 0, 0.0,
    (SELECT COUNT(*) FROM process_task WHERE status = 'DONE') / (SELECT COUNT(*) FROM process_task)), 4)),
  CONCAT('reviewCount=', (SELECT COUNT(*) FROM review_queue)),
  CONCAT('reviewRate=', ROUND(IF((SELECT COUNT(*) FROM process_task) = 0, 0.0,
    (SELECT COUNT(*) FROM review_queue) / (SELECT COUNT(*) FROM process_task)), 4)),
  CONCAT('agentRunCount=', (SELECT COUNT(*) FROM agent_run)),
  CONCAT('agentClosureRate=', ROUND(IF((SELECT COUNT(*) FROM agent_run) = 0, 0.0,
    (SELECT COUNT(*) FROM agent_run WHERE status = 'SUCCESS') / (SELECT COUNT(*) FROM agent_run)), 4)),
  CONCAT('totalTokens=', (SELECT COALESCE(SUM(total_tokens), 0) FROM agent_run)),
  CONCAT('totalCost=', (SELECT COALESCE(SUM(total_cost), 0) FROM agent_run)),
  CONCAT('p95DurationMs=', (SELECT COALESCE(MAX(d), 0) FROM (
      SELECT d, ROW_NUMBER() OVER (ORDER BY d) AS rn FROM (
        SELECT TIMESTAMPDIFF(SECOND, started_at, finished_at) * 1000 AS d
        FROM process_task
        WHERE started_at IS NOT NULL AND finished_at IS NOT NULL
      ) durations
    ) ranked WHERE rn = @pos + 1))
);
SQL
)"

SUMMARY_LINE="$(docker exec "$DB_CONTAINER" mysql -uroot -p"$DB_PASSWORD" -N -B worknexus \
  -e "$SUMMARY_SQL" 2>/dev/null | tr -d '\r' | tail -n 1)"
echo "演示数据汇总:"
echo "$SUMMARY_LINE"

if [ -n "${BASE_URL:-}" ]; then
  echo "查询提效看板接口: GET $BASE_URL/api/metrics/efficiency"
  curl -s "$BASE_URL/api/metrics/efficiency" | tr -d '\r\n'
  echo
fi
