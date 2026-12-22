#!/usr/bin/env bash
# WorkNexus 向量检索 recall@3 评测脚本（W8-2）
# 用法：
#   bash scripts/vector-eval.sh
# 可选环境变量：
#   VECTOR_PROVIDER   默认 qdrant；必须为 qdrant 才执行真实评测
#   QDRANT_URL        默认 http://localhost:6333
# 说明：索引与查询使用真实 BGE-small-zh 本地模型与 Qdrant REST；
#       评测输出只打印到终端，临时文件放系统临时目录，不写入仓库。
set -euo pipefail

VECTOR_PROVIDER="${VECTOR_PROVIDER:-qdrant}"
QDRANT_URL="${QDRANT_URL:-http://localhost:6333}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
FIXTURE="$SCRIPT_DIR/vector-eval-fixture.json"

path_for_native() {
  if command -v cygpath >/dev/null 2>&1; then
    cygpath -m "$1" 2>/dev/null || printf '%s' "$1"
  else
    printf '%s' "$1"
  fi
}

if [ "$VECTOR_PROVIDER" != "qdrant" ]; then
  echo "错误：vector-eval.sh 需要 VECTOR_PROVIDER=qdrant（当前：$VECTOR_PROVIDER）" >&2
  exit 2
fi

if [ ! -f "$FIXTURE" ]; then
  echo "错误：找不到评测样本文件 $FIXTURE" >&2
  exit 1
fi

if ! command -v curl >/dev/null 2>&1; then
  echo "错误：未找到 curl" >&2
  exit 1
fi

if ! curl -fsS --max-time 3 "${QDRANT_URL%/}/collections" >/dev/null 2>&1; then
  echo "错误：无法连接 Qdrant（$QDRANT_URL），请先启动服务（如 docker compose up -d qdrant）" >&2
  exit 1
fi

if command -v python >/dev/null 2>&1; then
  PYTHON_BIN="$(command -v python)"
elif command -v python3 >/dev/null 2>&1; then
  PYTHON_BIN="$(command -v python3)"
else
  echo "错误：未找到 python 或 python3" >&2
  exit 1
fi

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/wn-vector-eval.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT

FIXTURE_NATIVE="$(path_for_native "$FIXTURE")"
TSV_FILE="$TMP_DIR/fixture.tsv"

"$PYTHON_BIN" - "$FIXTURE_NATIVE" <<'PY' > "$TSV_FILE"
import json
import sys

with open(sys.argv[1], "r", encoding="utf-8") as fh:
    items = json.load(fh)

if not isinstance(items, list) or len(items) != 10:
    raise SystemExit("错误：vector-eval-fixture.json 必须包含 10 条样本")

keys = ("id", "doc_type", "failure_pattern", "expected_similar_type", "text")
for index, item in enumerate(items, start=1):
    if not isinstance(item, dict):
        raise SystemExit(f"错误：第 {index} 条样本不是 JSON 对象")
    for key in keys:
        value = item.get(key)
        if value is None or not str(value).strip():
            raise SystemExit(f"错误：第 {index} 条样本缺少字段 {key}")
    line = "\t".join(str(item[key]).replace("\t", " ").replace("\r", " ").replace("\n", " ")
                     for key in keys)
    print(line)
PY

if [ -n "${JAVA_HOME:-}" ] && { [ -x "$JAVA_HOME/bin/java" ] || [ -f "$JAVA_HOME/bin/java.exe" ]; }; then
  JAVA_BIN="$JAVA_HOME/bin/java"
elif [ -f "C:/Program Files/Java/jdk-25.0.5.0.2/bin/java.exe" ]; then
  JAVA_BIN="C:/Program Files/Java/jdk-25.0.5.0.2/bin/java.exe"
else
  JAVA_BIN="java"
fi

CP_FILE="$TMP_DIR/runtime-classpath.txt"
CP_NATIVE="$(path_for_native "$CP_FILE")"
if ! (cd "$REPO_ROOT" && bash mvn-local.sh -q -pl worknexus-api -am -DskipTests \
    compile dependency:build-classpath \
    -Dmdep.outputFile="$CP_NATIVE" -DincludeScope=runtime) >&2; then
  echo "错误：构建评测运行时 classpath 失败" >&2
  exit 1
fi
if [ ! -s "$CP_FILE" ]; then
  echo "错误：未生成运行时 classpath（$CP_FILE）" >&2
  exit 1
fi
RUNTIME_CLASSPATH="$(tr -d '\r\n' < "$CP_FILE")"

RUNNER_SRC="$TMP_DIR/VectorEvalRunner.java"
cat > "$RUNNER_SRC" <<'JAVA'
import com.worknexus.infra.vector.EmbeddingService;
import com.worknexus.infra.vector.VectorStoreService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class VectorEvalRunner {

    public static void main(String[] args) throws Exception {
        String qdrantUrl = args[0];
        Path fixture = Path.of(args[1]);
        List<Sample> samples = new ArrayList<>();
        for (String line : Files.readAllLines(fixture, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            if (parts.length < 5) {
                throw new IllegalArgumentException("invalid fixture line");
            }
            samples.add(new Sample(parts[0], parts[1], parts[2], parts[3], parts[4]));
        }
        if (samples.size() != 10) {
            System.err.println("ERROR: expected 10 samples but got " + samples.size());
            System.exit(1);
        }

        EmbeddingService embeddingService = new EmbeddingService();
        VectorStoreService store =
                new VectorStoreService(embeddingService, "qdrant", qdrantUrl);
        if (!store.ensureCollection()) {
            System.err.println("ERROR: cannot ensure Qdrant collection (url=" + qdrantUrl + ")");
            System.exit(1);
        }

        for (Sample sample : samples) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("eval_id", sample.id());
            payload.put("doc_type", sample.docType());
            payload.put("failure_pattern", sample.failurePattern());
            payload.put("expected_similar_type", sample.expectedType());
            payload.put("source", "vector-eval");
            store.upsert("vector-eval:" + sample.id(), sample.text(), payload);
        }

        int hits = 0;
        for (Sample sample : samples) {
            List<VectorStoreService.Match> matches = store.search(sample.text(), 3);
            boolean hit = false;
            List<String> top = new ArrayList<>();
            for (VectorStoreService.Match match : matches) {
                Map<String, Object> payload = match.payload();
                String id = String.valueOf(payload.get("eval_id"));
                Object type = payload.get("expected_similar_type");
                top.add(String.format(Locale.ROOT, "%s(%.4f)", id, match.score()));
                if (!sample.id().equals(id) && sample.expectedType().equals(type)) {
                    hit = true;
                }
            }
            if (hit) {
                hits++;
            }
            System.out.println(String.format(Locale.ROOT,
                    "%s expected=%s top3=%s hit=%s",
                    sample.id(), sample.expectedType(), top, hit ? "yes" : "no"));
        }

        double recall = (double) hits / samples.size();
        System.out.println(String.format(Locale.ROOT,
                "recall@3=%.4f (%d/%d)", recall, hits, samples.size()));
        if (recall < 0.6) {
            System.out.println("FAIL: recall@3 below 0.6");
            System.exit(1);
        }
        System.out.println("PASS: recall@3 >= 0.6");
    }

    private record Sample(
            String id, String docType, String failurePattern, String expectedType, String text) {
    }
}
JAVA

RUNNER_NATIVE="$(path_for_native "$RUNNER_SRC")"
TSV_NATIVE="$(path_for_native "$TSV_FILE")"
cd "$REPO_ROOT"
"$JAVA_BIN" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 \
  -cp "$RUNTIME_CLASSPATH" "$RUNNER_NATIVE" "$QDRANT_URL" "$TSV_NATIVE"
