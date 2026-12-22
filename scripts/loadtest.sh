#!/usr/bin/env bash
# WorkNexus load test against POST /api/imports (W8-3)
# Usage:
#   bash scripts/loadtest.sh
# Optional environment variables:
#   BASE_URL      application base URL, default http://localhost:8080
#   CONCURRENCY   concurrent requests, default 20
#   ROUNDS        total requests, default 100
#   MAX_P95_MS    P95 threshold in ms, default empty (no threshold)
#   OUT_DIR       JSON result directory, default ${TMPDIR:-/tmp}
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
CONCURRENCY="${CONCURRENCY:-20}"
ROUNDS="${ROUNDS:-100}"
MAX_P95_MS="${MAX_P95_MS:-}"
OUT_DIR="${OUT_DIR:-${TMPDIR:-/tmp}}"

case "$CONCURRENCY" in
  ''|*[!0-9]*) echo "ERROR: CONCURRENCY must be a positive integer" >&2; exit 2 ;;
esac
case "$ROUNDS" in
  ''|*[!0-9]*) echo "ERROR: ROUNDS must be a positive integer" >&2; exit 2 ;;
esac
if [ "$CONCURRENCY" -le 0 ] || [ "$ROUNDS" -le 0 ]; then
  echo "ERROR: CONCURRENCY and ROUNDS must be greater than 0" >&2
  exit 2
fi

if command -v python >/dev/null 2>&1; then
  PYTHON_BIN="$(command -v python)"
elif command -v python3 >/dev/null 2>&1; then
  PYTHON_BIN="$(command -v python3)"
else
  echo "ERROR: python or python3 not found" >&2
  exit 1
fi

# Native Windows programs (curl.exe etc.) do not understand MSYS paths
path_for_native() {
  if command -v cygpath >/dev/null 2>&1; then
    cygpath -m "$1" 2>/dev/null || printf '%s' "$1"
  else
    printf '%s' "$1"
  fi
}

WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/wn-loadtest.XXXXXX")"
trap 'rm -rf "$WORK_DIR"' EXIT

mkdir -p "$OUT_DIR"
OUT_DIR_NATIVE="$(path_for_native "$OUT_DIR")"
WORK_DIR_NATIVE="$(path_for_native "$WORK_DIR")"
PAYLOAD_FILE="$WORK_DIR/payload.json"
PAYLOAD_FILE_NATIVE="$(path_for_native "$PAYLOAD_FILE")"

# Build a valid JSON request body; payloadJson is itself valid JSON text
"$PYTHON_BIN" -c '
import json, sys
payload = {
    "workspaceId": 1,
    "operatorId": 101,
    "fileName": "loadtest.txt",
    "mime": "text/plain",
    "sizeBytes": 64,
    "sourceType": "UPLOAD_DOC",
    "importMode": "FULL_PIPELINE",
    "payloadJson": json.dumps({"doc_type": "loadtest", "amount": 100}, ensure_ascii=False),
}
with open(sys.argv[1], "w", encoding="utf-8") as f:
    json.dump(payload, f, ensure_ascii=False)
' "$PAYLOAD_FILE_NATIVE"

START_TS="$("$PYTHON_BIN" -c 'import time; print(time.time())')"

# Fire ROUNDS requests with xargs -P; each request writes "http_code time_total" to its own file
export LT_BASE_URL="$BASE_URL"
export LT_PAYLOAD_FILE="$PAYLOAD_FILE_NATIVE"
export LT_WORK_DIR="$WORK_DIR_NATIVE"

seq 1 "$ROUNDS" | xargs -P "$CONCURRENCY" -I{} sh -c '
  out="$LT_WORK_DIR/req-{}.txt"
  body="$LT_WORK_DIR/body-{}.out"
  res="$(curl -sS -o "$body" -w "%{http_code} %{time_total}" \
    -X POST -H "Content-Type: application/json" \
    --data-binary @"$LT_PAYLOAD_FILE" "$LT_BASE_URL/api/imports" 2>/dev/null)" || res="000 0"
  if [ -z "$res" ]; then res="000 0"; fi
  printf "%s\n" "$res" > "$out"
'

END_TS="$("$PYTHON_BIN" -c 'import time; print(time.time())')"
TS="$(date +%Y%m%d%H%M%S)"
OUT_JSON="$OUT_DIR/loadtest-$TS.json"
OUT_JSON_NATIVE="$(path_for_native "$OUT_JSON")"

AGG_RC=0
if SUMMARY="$("$PYTHON_BIN" - "$WORK_DIR_NATIVE" "$OUT_JSON_NATIVE" "$TS" "$BASE_URL" \
  "$CONCURRENCY" "$ROUNDS" "$START_TS" "$END_TS" "$MAX_P95_MS" <<'PY'
import glob
import json
import math
import os
import sys

(work_dir, out_json, ts, base_url, concurrency, rounds,
 start_ts, end_ts, max_p95_raw) = sys.argv[1:10]

codes = []
latencies_ms = []
for path in sorted(glob.glob(os.path.join(work_dir, "req-*.txt"))):
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            parts = line.split()
            try:
                code = int(parts[0])
            except (ValueError, IndexError):
                code = 0
            try:
                latency_s = float(parts[1])
            except (ValueError, IndexError):
                latency_s = 0.0
            codes.append(code)
            latencies_ms.append(max(0.0, latency_s * 1000.0))

total = len(codes)
success = sum(1 for c in codes if 200 <= c < 300)
errors = total - success
error_rate_percent = (errors / total * 100.0) if total else 100.0

latencies_ms.sort()


def percentile(values, p):
    if not values:
        return 0.0
    rank = max(1, math.ceil(p / 100.0 * len(values)))
    return values[min(rank, len(values)) - 1]


p50 = percentile(latencies_ms, 50)
p95 = percentile(latencies_ms, 95)
p99 = percentile(latencies_ms, 99)
avg = (sum(latencies_ms) / total) if total else 0.0
wall = max(0.0, float(end_ts) - float(start_ts))
throughput = (total / wall) if wall > 0 else 0.0

max_p95 = None
if max_p95_raw.strip() != "":
    try:
        max_p95 = float(max_p95_raw)
    except ValueError:
        max_p95 = None

passed = total > 0 and error_rate_percent <= 1.0
if max_p95 is not None and p95 > max_p95:
    passed = False

summary = {
    "timestamp": ts,
    "baseUrl": base_url,
    "concurrency": int(concurrency),
    "rounds": int(rounds),
    "totalRequests": total,
    "successCount": success,
    "errorCount": errors,
    "errorRatePercent": round(error_rate_percent, 4),
    "p50Ms": round(p50, 3),
    "p95Ms": round(p95, 3),
    "p99Ms": round(p99, 3),
    "minMs": round(latencies_ms[0], 3) if latencies_ms else 0.0,
    "maxMs": round(latencies_ms[-1], 3) if latencies_ms else 0.0,
    "avgMs": round(avg, 3),
    "wallSeconds": round(wall, 3),
    "throughputRps": round(throughput, 3),
    "maxP95Ms": max_p95,
    "passed": passed,
}
with open(out_json, "w", encoding="utf-8") as f:
    json.dump(summary, f, indent=2, ensure_ascii=False)
    f.write("\n")

print(json.dumps(summary, indent=2, ensure_ascii=False))
print("SUMMARY: total={} success={} errors={} errorRate={}% p50={}ms p95={}ms p99={}ms throughput={}req/s json={}".format(
    total, success, errors, round(error_rate_percent, 4),
    round(p50, 3), round(p95, 3), round(p99, 3), round(throughput, 3), out_json))

if max_p95 is not None and p95 > max_p95:
    print("FAIL: p95 {}ms exceeds MAX_P95_MS {}ms".format(round(p95, 3), max_p95), file=sys.stderr)
    sys.exit(1)
if error_rate_percent > 1.0:
    print("FAIL: error rate {}% exceeds 1%".format(round(error_rate_percent, 4)), file=sys.stderr)
    sys.exit(1)
sys.exit(0)
PY
)"; then
  AGG_RC=0
else
  AGG_RC=$?
fi

printf '%s\n' "$SUMMARY"
exit "$AGG_RC"
