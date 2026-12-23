#!/usr/bin/env bash
# WorkNexus concurrency gradient load test (W9-3)
# Reuses scripts/loadtest.sh for each concurrency level and prints JSON paths + summary.
# Usage:
#   bash scripts/loadtest-matrix.sh
# Optional environment variables:
#   BASE_URL          application base URL, default http://localhost:8080
#   LEVELS            concurrency levels, default "20 50 100"
#   ROUNDS_PER_LEVEL  requests per level, default 100
#   MAX_P95_MS        optional P95 threshold in ms, forwarded to loadtest.sh
#   OUT_DIR           JSON result root directory, default a temp directory (never the repo)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LOADTEST="$SCRIPT_DIR/loadtest.sh"

BASE_URL="${BASE_URL:-http://localhost:8080}"
LEVELS="${LEVELS:-20 50 100}"
ROUNDS_PER_LEVEL="${ROUNDS_PER_LEVEL:-100}"
MAX_P95_MS="${MAX_P95_MS:-}"

if [ ! -f "$LOADTEST" ]; then
  echo "ERROR: loadtest.sh not found: $LOADTEST" >&2
  exit 1
fi

case "$ROUNDS_PER_LEVEL" in
  ''|*[!0-9]*) echo "ERROR: ROUNDS_PER_LEVEL must be a positive integer" >&2; exit 2 ;;
esac
if [ "$ROUNDS_PER_LEVEL" -le 0 ]; then
  echo "ERROR: ROUNDS_PER_LEVEL must be greater than 0" >&2
  exit 2
fi

# Validate LEVELS up front so a bad value fails before any load is generated
for level in $LEVELS; do
  case "$level" in
    ''|*[!0-9]*) echo "ERROR: LEVELS must contain positive integers, got: $level" >&2; exit 2 ;;
  esac
  if [ "$level" -le 0 ]; then
    echo "ERROR: LEVELS must contain positive integers, got: $level" >&2
    exit 2
  fi
done
if [ -z "$(printf '%s' "$LEVELS" | tr -d '[:space:]')" ]; then
  echo "ERROR: LEVELS must not be empty" >&2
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

if [ -z "${OUT_DIR:-}" ]; then
  OUT_DIR="$(mktemp -d "${TMPDIR:-/tmp}/wn-loadtest-matrix.XXXXXX")"
else
  mkdir -p "$OUT_DIR"
fi
OUT_DIR="$(cd "$OUT_DIR" && pwd)"

echo "MATRIX CONFIG: BASE_URL=$BASE_URL LEVELS=\"$LEVELS\" ROUNDS_PER_LEVEL=$ROUNDS_PER_LEVEL OUT_DIR=$OUT_DIR"

FAILED_LEVELS=0
ROWS=()

for level in $LEVELS; do
  LEVEL_DIR="$OUT_DIR/level-$level"
  mkdir -p "$LEVEL_DIR"

  echo "----- LEVEL concurrency=$level rounds=$ROUNDS_PER_LEVEL -----"
  if OUTPUT="$(BASE_URL="$BASE_URL" \
      CONCURRENCY="$level" \
      ROUNDS="$ROUNDS_PER_LEVEL" \
      OUT_DIR="$LEVEL_DIR" \
      MAX_P95_MS="$MAX_P95_MS" \
      bash "$LOADTEST" 2>&1)"; then
    LEVEL_RC=0
  else
    LEVEL_RC=$?
  fi
  printf '%s\n' "$OUTPUT"

  SUMMARY_LINE="$(printf '%s\n' "$OUTPUT" | grep -E '^SUMMARY:' | tail -n 1 || true)"
  JSON_PATH=""
  if [ -n "$SUMMARY_LINE" ]; then
    JSON_PATH="${SUMMARY_LINE##* json=}"
  fi

  if [ "$LEVEL_RC" -ne 0 ]; then
    FAILED_LEVELS=$((FAILED_LEVELS + 1))
  fi

  if [ -n "$JSON_PATH" ] && [ -f "$JSON_PATH" ]; then
    ROW="$("$PYTHON_BIN" - "$JSON_PATH" "$LEVEL_RC" <<'PY'
import json
import sys

json_path = sys.argv[1]
rc = sys.argv[2]
with open(json_path, "r", encoding="utf-8") as f:
    s = json.load(f)
print("concurrency={} rc={} total={} errors={} errorRate={}% p50={}ms p95={}ms p99={}ms throughput={}req/s passed={} json={}".format(
    s.get("concurrency"), rc, s.get("totalRequests"), s.get("errorCount"),
    s.get("errorRatePercent"), s.get("p50Ms"), s.get("p95Ms"), s.get("p99Ms"),
    s.get("throughputRps"), s.get("passed"), json_path))
PY
)"
  else
    ROW="concurrency=$level rc=$LEVEL_RC json=(missing)"
  fi
  ROWS+=("$ROW")
  echo "LEVEL RESULT: $ROW"
done

echo "----- MATRIX SUMMARY -----"
for row in "${ROWS[@]}"; do
  echo "SUMMARY ROW: $row"
done

if [ "$FAILED_LEVELS" -ne 0 ]; then
  echo "MATRIX FAIL: $FAILED_LEVELS level(s) failed" >&2
  exit 1
fi

echo "MATRIX OK"
