#!/usr/bin/env bash
# WorkNexus 四条主线演示脚本（W6-2C）
# 用法：
#   bash scripts/demo.sh
# 可选环境变量：
#   BASE_URL            应用地址，默认 http://localhost:8080
#   DB_CONTAINER        MySQL 容器名，默认 worknexus-mysql-1（compose 项目 worknexus）
#   DB_PASSWORD         MySQL root 口令；未设置时从仓库根 .env 的 DB_PASSWORD= 读取
#   DEMO_SKIP_FIXTURE   设为 1 时跳过演示数据 fixture 导入
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
DB_CONTAINER="${DB_CONTAINER:-worknexus-mysql-1}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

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

# 选择可用的 python 解释器解析 JSON
if command -v python >/dev/null 2>&1; then
  PYTHON_BIN="$(command -v python)"
elif command -v python3 >/dev/null 2>&1; then
  PYTHON_BIN="$(command -v python3)"
else
  echo "错误：未找到 python 或 python3" >&2
  exit 1
fi

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/wn-demo.XXXXXX")"
# 原生 Windows 程序（curl.exe 等）不识别 MSYS 路径，转成盘符形式
path_for_native() {
  if command -v cygpath >/dev/null 2>&1; then
    cygpath -m "$1" 2>/dev/null || printf '%s' "$1"
  else
    printf '%s' "$1"
  fi
}
trap 'rm -rf "$TMP_DIR"' EXIT
LAST_BODY=""

# 从标准输入 JSON 中按 Python 表达式抽取字段；d 为解析后的 JSON 对象
json_get() {
  local expr="$1"
  "$PYTHON_BIN" -c '
import json, sys
d = json.load(sys.stdin)
v = eval(sys.argv[1], {"__builtins__": __builtins__}, {"d": d})
if isinstance(v, (dict, list, bool)):
    print(json.dumps(v, ensure_ascii=False))
elif v is None:
    print("")
else:
    print(v)
' "$expr"
}

# 从 publish 响应中尽量解析 assignmentId（兼容直接字段、列表、嵌套结构）
json_get_assignment() {
  "$PYTHON_BIN" -c '
import json, sys
d = json.load(sys.stdin)
cand = None
if isinstance(d, dict):
    if d.get("assignmentId") is not None:
        cand = d["assignmentId"]
    elif d.get("assignmentIds"):
        cand = d["assignmentIds"][0]
    elif d.get("ids"):
        cand = d["ids"][0]
    elif d.get("assignments"):
        first = d["assignments"][0]
        cand = first.get("assignmentId", first.get("id")) if isinstance(first, dict) else first
elif isinstance(d, list) and d:
    first = d[0]
    cand = first.get("assignmentId", first.get("id")) if isinstance(first, dict) else first
print("" if cand is None else cand)
'
}

# HTTP 调用：打印请求与响应状态，校验期望状态码，结果正文放入 LAST_BODY
api() {
  local method="$1"
  local path="$2"
  local data="${3:-}"
  local expect="${4:-200}"
  local out="$TMP_DIR/response.body"
  local code

  if [ "$method" = "GET" ]; then
    echo "→ GET $path"
    code="$(curl -sS -o "$(path_for_native "$out")" -w '%{http_code}' "$BASE_URL$path")" || {
      echo "请求失败: GET $path" >&2
      exit 1
    }
  else
    echo "→ $method $path"
    echo "  请求体: $data"
    code="$(curl -sS -o "$(path_for_native "$out")" -w '%{http_code}' -X "$method" \
      -H 'Content-Type: application/json' -d "$data" "$BASE_URL$path")" || {
      echo "请求失败: $method $path" >&2
      exit 1
    }
  fi
  echo "← HTTP $code"
  LAST_BODY="$(cat "$out")"
  if [ "$code" != "$expect" ]; then
    echo "✗ $method $path 期望 HTTP $expect，实际 HTTP $code" >&2
    echo "响应体: $LAST_BODY" >&2
    exit 1
  fi
}

# 上传文件：POST /api/files/upload（multipart），打印请求与响应状态，校验期望状态码，结果正文放入 LAST_BODY
# 参数：文件路径、MIME 类型、期望状态码（默认 200）
upload_file() {
  local file_path="$1"
  local mime="$2"
  local expect="${3:-200}"
  local out="$TMP_DIR/upload.body"
  local code

  echo "→ POST /api/files/upload (file=$(basename "$file_path"), mime=$mime)"
  code="$(curl -sS -o "$(path_for_native "$out")" -w '%{http_code}' \
    -F "file=@$(path_for_native "$file_path");type=$mime" \
    -F workspaceId=1 -F uploaderId=101 \
    "$BASE_URL/api/files/upload")" || {
    echo "请求失败: POST /api/files/upload" >&2
    exit 1
  }
  echo "← HTTP $code"
  LAST_BODY="$(cat "$out")"
  if [ "$code" != "$expect" ]; then
    echo "✗ POST /api/files/upload 期望 HTTP $expect，实际 HTTP $code" >&2
    echo "响应体: $LAST_BODY" >&2
    exit 1
  fi
}

# 通过 mysql 客户端查询（用于 publish 响应未返回 assignmentId 时的兜底）
db_query() {
  local sql="$1"
  local value=""
  value="$(docker exec "$DB_CONTAINER" mysql -uroot -p"$DB_PASSWORD" -N -B worknexus \
    -e "$sql" 2>/dev/null | tr -d '\r' | head -n 1 || true)"
  printf '%s' "$value"
}

# 1. 准备演示数据
if [ "${DEMO_SKIP_FIXTURE:-0}" = "1" ]; then
  echo "跳过 fixture（DEMO_SKIP_FIXTURE=1）"
else
  echo "加载演示数据 fixture: scripts/demo-fixture.sql"
  docker exec -i "$DB_CONTAINER" mysql -uroot -p"$DB_PASSWORD" worknexus \
    < "$SCRIPT_DIR/demo-fixture.sql" 2>/dev/null
  echo "fixture 已加载"
fi

TS="$(date +%Y%m%d%H%M%S)"

echo
echo "===== 主线 1：先上传再导入 -> 流水线 -> 归档 ====="

# 步骤 1：生成临时 UTF-8 文本文件并上传，得到 textFileAssetId
TEXT_FILE="$TMP_DIR/demo-$TS.txt"
printf '%s' '{"title":"Demo Report","amount":100}' > "$TEXT_FILE"
upload_file "$TEXT_FILE" "text/plain" 200
TEXT_FILE_ASSET_ID="$(printf '%s' "$LAST_BODY" | json_get "d['fileAssetId']")"
echo "   文本上传响应: $LAST_BODY"
echo "   textFileAssetId=$TEXT_FILE_ASSET_ID"

# 步骤 2：生成临时 PNG 文件（PNG 魔数 + 任意字节）并上传，得到 imageFileAssetId
PNG_FILE="$TMP_DIR/demo-image-$TS.png"
"$PYTHON_BIN" -c 'import sys
with open(sys.argv[1], "wb") as f:
    f.write(b"\x89PNG\r\n\x1a\n" + b"W7-2-demo-png")' "$(path_for_native "$PNG_FILE")"
upload_file "$PNG_FILE" "image/png" 200
IMAGE_FILE_ASSET_ID="$(printf '%s' "$LAST_BODY" | json_get "d['fileAssetId']")"
echo "   图片上传响应: $LAST_BODY"
echo "   imageFileAssetId=$IMAGE_FILE_ASSET_ID"

# 打印上传得到的文件元数据与预签名 URL 摘要
api GET "/api/files/$TEXT_FILE_ASSET_ID" "" 200
echo "   文本文件元数据: $LAST_BODY"
api GET "/api/files/$TEXT_FILE_ASSET_ID/url" "" 200
TEXT_FILE_PRESIGNED_URL="$(printf '%s' "$LAST_BODY" | json_get "d['url']")"
echo "   文本文件预签名 URL 摘要: $(printf '%s' "$LAST_BODY" | json_get "d['url'][:80]")... (expiresSeconds=$(printf '%s' "$LAST_BODY" | json_get "d['expiresSeconds']"))"
TEXT_FILE_DOWNLOAD_URL="$BASE_URL$TEXT_FILE_PRESIGNED_URL"
case "$TEXT_FILE_PRESIGNED_URL" in
  http://*|https://*) TEXT_FILE_DOWNLOAD_URL="$TEXT_FILE_PRESIGNED_URL" ;;
esac
DOWNLOADED_TEXT_FILE="$TMP_DIR/downloaded-$TS.txt"
echo "→ 预签名 URL 真实下载文本文件: $DOWNLOADED_TEXT_FILE"
curl -sS -o "$(path_for_native "$DOWNLOADED_TEXT_FILE")" "$TEXT_FILE_DOWNLOAD_URL" || {
  echo "✗ 文本文件下载失败: $TEXT_FILE_DOWNLOAD_URL" >&2
  exit 1
}
if cmp -s "$TEXT_FILE" "$DOWNLOADED_TEXT_FILE"; then
  DOWNLOADED_SIZE="$(wc -c < "$DOWNLOADED_TEXT_FILE" | tr -d '[:space:]')"
  echo "← 下载字节一致: sizeBytes=$DOWNLOADED_SIZE"
else
  echo "✗ 下载内容与上传文件字节不一致: $TEXT_FILE_PRESIGNED_URL" >&2
  exit 1
fi
api GET "/api/files/$IMAGE_FILE_ASSET_ID" "" 200
echo "   图片文件元数据: $LAST_BODY"
api GET "/api/files/$IMAGE_FILE_ASSET_ID/url" "" 200
echo "   图片文件预签名 URL 摘要: $(printf '%s' "$LAST_BODY" | json_get "d['url'][:80]")... (expiresSeconds=$(printf '%s' "$LAST_BODY" | json_get "d['expiresSeconds']"))"

# 步骤 3：图片仅登记元数据（带 fileAssetId、不传 payloadJson，不跑流水线）
IMAGE_IMPORT_PAYLOAD="{\"workspaceId\":1,\"operatorId\":101,\"fileAssetId\":$IMAGE_FILE_ASSET_ID,\"sourceType\":\"UPLOAD_DOC\",\"importMode\":\"FULL_PIPELINE\"}"
api POST /api/imports "$IMAGE_IMPORT_PAYLOAD" 200
IMAGE_DOCUMENT_ID="$(printf '%s' "$LAST_BODY" | json_get "d['documentId']")"
echo "   图片仅登记元数据: documentId=$IMAGE_DOCUMENT_ID（不跑流水线）"

# 步骤 4：文本文件复用已上传 fileAssetId 导入（带 payloadJson），后续流水线与审计沿用原逻辑
PAYLOAD1="{\"workspaceId\":1,\"operatorId\":101,\"fileAssetId\":$TEXT_FILE_ASSET_ID,\"sourceType\":\"UPLOAD_DOC\",\"importMode\":\"FULL_PIPELINE\",\"payloadJson\":\"{\\\"title\\\":\\\"Demo Report\\\",\\\"amount\\\":100}\"}"
api POST /api/imports "$PAYLOAD1" 200
DOCUMENT_ID="$(printf '%s' "$LAST_BODY" | json_get "d['documentId']")"
DATA_RECORD_ID="$(printf '%s' "$LAST_BODY" | json_get "d['dataRecordId']")"
echo "   documentId=$DOCUMENT_ID, dataRecordId=$DATA_RECORD_ID"

api POST /api/pipeline/full "{\"dataRecordId\":$DATA_RECORD_ID}" 200
TASK_ID="$(printf '%s' "$LAST_BODY" | json_get "d['taskId']")"
echo "   taskId=$TASK_ID"

echo "→ GET /api/pipeline/tasks/$TASK_ID/progress (SSE，最多等待 3 秒)"
SSE_OUTPUT="$(curl -sS --max-time 3 -N "$BASE_URL/api/pipeline/tasks/$TASK_ID/progress" 2>/dev/null | head -n 5 || true)"
if [ -n "$SSE_OUTPUT" ]; then
  printf '%s\n' "$SSE_OUTPUT"
else
  echo "   (3 秒内无事件：流水线已同步执行完成，符合预期)"
fi

api GET "/api/tasks/$TASK_ID/snapshots/RECONSTRUCT" "" 200
echo "   RECONSTRUCT snapshotKey=$(printf '%s' "$LAST_BODY" | json_get "d['snapshotKey']")"
echo "   RECONSTRUCT content[:160]=$(printf '%s' "$LAST_BODY" | json_get "d['content'][:160]")"

api GET "/api/audit-logs?targetType=DOCUMENT&targetId=$DOCUMENT_ID&limit=5" "" 200
echo "   审计日志: $LAST_BODY"

echo
echo "===== 主线 2：低置信 -> 人工确认 ====="
PAYLOAD2='{"workspaceId":1,"operatorId":101,"fileName":"demo2-'"$TS"'.txt","mime":"text/plain","sizeBytes":8,"sourceType":"UPLOAD_DOC","importMode":"FULL_PIPELINE","payloadJson":"{\"doc_type\":\"unknown\",\"amount\":7}"}'
api POST /api/imports "$PAYLOAD2" 200
RECORD2="$(printf '%s' "$LAST_BODY" | json_get "d['dataRecordId']")"
echo "   record2=$RECORD2 (documentId=$(printf '%s' "$LAST_BODY" | json_get "d['documentId']"))"

api POST /api/pipeline/classify-smart "{\"dataRecordId\":$RECORD2}" 200
NEED_HUMAN="$(printf '%s' "$LAST_BODY" | json_get "d['needHuman']")"
echo "   needHuman=$NEED_HUMAN, basisType=$(printf '%s' "$LAST_BODY" | json_get "d['basisType']"), confidence=$(printf '%s' "$LAST_BODY" | json_get "d['confidence']")"

api GET "/api/reviews?status=PENDING" "" 200
REVIEW_COUNT="$(printf '%s' "$LAST_BODY" | json_get "len(d)")"
if [ "$REVIEW_COUNT" = "0" ]; then
  echo "   待复核列表为空，跳过人工确认提交"
else
  REVIEW_ID="$(printf '%s' "$LAST_BODY" | json_get "d[-1]['id']")"
  echo "   待复核数量=$REVIEW_COUNT，取最新 reviewId=$REVIEW_ID"
  # 说明：category.rule_expr 为 MySQL JSON 列，必须写入合法 JSON；
  # 因此 ruleExpr 字段值取 JSON 字符串字面量 "amount>=5"（即 Java 收到的字符串为 "amount>=5"，含引号）。
  SUBMIT_PAYLOAD='{"humanPayload":"{\"title\":\"Reviewed\",\"amount\":7}","correctedCategoryId":1,"ruleExpr":"\"amount>=5\""}'
  api POST "/api/reviews/$REVIEW_ID/submit" "$SUBMIT_PAYLOAD" 200
  echo "   status=$(printf '%s' "$LAST_BODY" | json_get "d['status']"), evalDatasetId=$(printf '%s' "$LAST_BODY" | json_get "d['evalDatasetId']")"
fi

echo
echo "===== 主线 2B：Agent EXCEPTION 补救 ====="
# 非法 doc_type（数字而非字符串）使 VALIDATE 失败，触发 Agent EXCEPTION 补救分支
PAYLOAD2B='{"workspaceId":1,"operatorId":101,"fileName":"demo2b-'"$TS"'.txt","mime":"text/plain","sizeBytes":27,"sourceType":"UPLOAD_DOC","importMode":"FULL_PIPELINE","payloadJson":"{\"doc_type\":123,\"amount\":7}"}'
api POST /api/imports "$PAYLOAD2B" 200
RECORD2B="$(printf '%s' "$LAST_BODY" | json_get "d['dataRecordId']")"
echo "   record2b=$RECORD2B (documentId=$(printf '%s' "$LAST_BODY" | json_get "d['documentId']"))"

api POST /api/pipeline/full "{\"dataRecordId\":$RECORD2B}" 200
TASK_ID_2B="$(printf '%s' "$LAST_BODY" | json_get "d['taskId']")"
echo "   taskId=$TASK_ID_2B"

TRIGGER_REASON="$(db_query "SELECT trigger_reason FROM agent_run WHERE task_id=$TASK_ID_2B ORDER BY id DESC LIMIT 1")"
if [ "$TRIGGER_REASON" != "EXCEPTION" ]; then
  echo "✗ 主线 2B 期望 agent_run.trigger_reason=EXCEPTION，实际: $TRIGGER_REASON" >&2
  exit 1
fi
AGENT_STEP_COUNT="$(db_query "SELECT COUNT(*) FROM agent_step WHERE run_id=(SELECT id FROM agent_run WHERE task_id=$TASK_ID_2B ORDER BY id DESC LIMIT 1)")"
if ! [[ "$AGENT_STEP_COUNT" =~ ^[0-9]+$ ]] || [ "$AGENT_STEP_COUNT" -le 0 ]; then
  echo "✗ 主线 2B 期望 agent_step 数 > 0，实际: $AGENT_STEP_COUNT" >&2
  exit 1
fi
TASK_STATUS_2B="$(db_query "SELECT status FROM process_task WHERE id=$TASK_ID_2B")"
echo "   trigger_reason=$TRIGGER_REASON, agent_step=$AGENT_STEP_COUNT, taskStatus=$TASK_STATUS_2B"
if [ "$TASK_STATUS_2B" = "MANUAL_REVIEW" ]; then
  echo "   流水线转入 MANUAL_REVIEW（非法 doc_type 校验仍失败，属预期）"
fi

api GET "/api/tasks/$TASK_ID_2B/snapshots/VALIDATE" "" 200
echo "   VALIDATE snapshotKey=$(printf '%s' "$LAST_BODY" | json_get "d['snapshotKey']")"
echo "   VALIDATE content[:160]=$(printf '%s' "$LAST_BODY" | json_get "d['content'][:160]")"

echo
echo "===== 主线 3：任务书 -> 分发 -> 回执 ====="
TEMPLATE_PAYLOAD='{"name":"Demo Template '"$TS"'","itemsJson":"[{\"title\":\"Item A\"}]","deptId":3,"createdBy":101}'
api POST /api/tasks/task-templates "$TEMPLATE_PAYLOAD" 200
TEMPLATE_ID="$(printf '%s' "$LAST_BODY" | json_get "d['id']")"
echo "   templateId=$TEMPLATE_ID"

BOOK_PAYLOAD="{\"templateId\":$TEMPLATE_ID,\"title\":\"Demo Book $TS\",\"periodStart\":\"2026-12-01\",\"periodEnd\":\"2026-12-31\",\"deptId\":3,\"creatorId\":101}"
api POST /api/tasks/task-books "$BOOK_PAYLOAD" 200
BOOK_ID="$(printf '%s' "$LAST_BODY" | json_get "d['bookId']")"
echo "   bookId=$BOOK_ID"

api POST "/api/tasks/task-books/$BOOK_ID/publish" '{"mode":"BY_PERSON","targetIds":[103]}' 200
echo "   publish 响应: $LAST_BODY"
ASSIGNMENT_ID="$(printf '%s' "$LAST_BODY" | json_get_assignment)"
if [ -z "$ASSIGNMENT_ID" ]; then
  echo "   publish 响应未包含 assignmentId，从 task_assignment 表查询 assignee=103 的首条分配"
  ASSIGNMENT_ID="$(db_query "SELECT id FROM task_assignment WHERE task_book_id = $BOOK_ID AND assignee_id = 103 ORDER BY id LIMIT 1")"
fi
if [ -z "$ASSIGNMENT_ID" ]; then
  echo "✗ 无法解析 assignmentId" >&2
  exit 1
fi
echo "   assignmentId=$ASSIGNMENT_ID"

# attachmentsJson 为 TaskService 校验必填的 JSON 数组字符串
api POST "/api/tasks/assignments/$ASSIGNMENT_ID/receipt" \
  '{"submitterId":103,"content":"done","attachmentsJson":"[]"}' 200
echo "   receiptId=$(printf '%s' "$LAST_BODY" | json_get "d['receiptId']")"

api PUT "/api/tasks/assignments/$ASSIGNMENT_ID/progress" '{"status":"DONE","progress":100}' 200
echo "   进度更新: $LAST_BODY"

api GET "/api/tasks/task-books/$BOOK_ID/summary" "" 200
echo "   汇总: $LAST_BODY"

api GET "/api/tasks/task-books/$BOOK_ID/weekly-report" "" 200
echo "   周报:"
printf '%s\n' "$LAST_BODY"

echo
echo "===== 主线 4：下发 -> 确认 -> 只读查看 -> 撤销 ====="
api POST "/api/documents/$DOCUMENT_ID/distribute" \
  '{"sourceOwnerId":101,"targetUserIds":[103],"withCopy":true}' 200
DISTRIBUTION_ID="$(printf '%s' "$LAST_BODY" | json_get "d['ids'][0]")"
echo "   distributionId=$DISTRIBUTION_ID"

api POST "/api/distributions/$DISTRIBUTION_ID/accept" '{"userId":103}' 200
echo "   接收: $LAST_BODY"

api GET "/api/documents/$DOCUMENT_ID/view?userId=103" "" 200
echo "   只读查看(103) HTTP 200: $LAST_BODY"

api POST "/api/distributions/$DISTRIBUTION_ID/revoke" '{"userId":101}' 200
echo "   撤销: $LAST_BODY"

api GET "/api/documents/$DOCUMENT_ID/view?userId=103" "" 403
echo "   撤销后查看(103) HTTP 403（符合预期）: $LAST_BODY"

api POST "/api/documents/$DOCUMENT_ID/distribute" \
  '{"sourceOwnerId":103,"targetUserIds":[101],"withCopy":false}' 403
if printf '%s' "$LAST_BODY" | grep -q '40303'; then
  echo "   反向下发返回 40303（符合预期）: $LAST_BODY"
else
  echo "✗ 反向下发响应缺少 40303: $LAST_BODY" >&2
  exit 1
fi

api GET "/api/audit-logs?targetType=DOCUMENT&targetId=$DOCUMENT_ID&limit=10" "" 200
echo "   审计日志: $LAST_BODY"

echo
echo "===== ACL 到期回收 ====="
# 授予一条 expiresAt 为过去时间的只读 ACL（104 未接收过该文档下发）
PAST_EXPIRES_AT="$("$PYTHON_BIN" -c 'import datetime
print((datetime.datetime.now() - datetime.timedelta(days=1)).strftime("%Y-%m-%d %H:%M:%S"))')"
api POST "/api/documents/$DOCUMENT_ID/share" \
  "{\"targetUserId\":104,\"grantedBy\":101,\"expiresAt\":\"$PAST_EXPIRES_AT\"}" 200
echo "   过期分享 aclId=$(printf '%s' "$LAST_BODY" | json_get "d['aclId']"), expiresAt=$PAST_EXPIRES_AT"

api POST /api/documents/acl/expire '{}' 200
EXPIRED_COUNT="$(printf '%s' "$LAST_BODY" | json_get "d['expiredCount']")"
echo "   ACL 到期回收 expiredCount=$EXPIRED_COUNT"

api GET "/api/documents/$DOCUMENT_ID/view?userId=104" "" 403
echo "   到期回收后查看(104) HTTP 403（符合预期）: $LAST_BODY"

echo
echo "===== 收尾：MCP 与提效看板 ====="
api POST /mcp '{"jsonrpc":"2.0","id":1,"method":"tools/list"}' 200
TOOL_NAMES="$(printf '%s' "$LAST_BODY" | json_get "', '.join(t['name'] for t in d['result']['tools'])")"
echo "   MCP 工具: $TOOL_NAMES"

api GET /api/metrics/efficiency "" 200
echo "   提效看板: $LAST_BODY"

echo
echo "DEMO OK"
