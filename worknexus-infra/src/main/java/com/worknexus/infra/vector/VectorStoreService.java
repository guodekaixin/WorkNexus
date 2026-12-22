package com.worknexus.infra.vector;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Qdrant REST 向量检索封装（使用 JDK HttpClient，不引入 Qdrant Java 客户端）。
 *
 * <p>provider=stub（默认）时所有写操作空操作、检索返回空列表；provider=qdrant 时调用真实服务。
 * 所有 HTTP/模型调用失败只记录 warn 日志并返回空/无操作，绝不阻断主链路。
 */
public class VectorStoreService {

    public static final String COLLECTION = "worknexus";
    public static final int DIMENSION = EmbeddingService.DIMENSION;
    public static final String PROVIDER_STUB = "stub";
    public static final String PROVIDER_QDRANT = "qdrant";
    public static final double SCORE_THRESHOLD = 0.35;

    private static final Logger log = LoggerFactory.getLogger(VectorStoreService.class);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final EmbeddingService embeddingService;
    private final boolean qdrantEnabled;
    private final String qdrantUrl;
    private final HttpClient httpClient;
    private final Object collectionLock = new Object();
    private volatile boolean collectionReady;

    public VectorStoreService(EmbeddingService embeddingService, String provider, String qdrantUrl) {
        this.embeddingService = embeddingService;
        this.qdrantEnabled = PROVIDER_QDRANT.equalsIgnoreCase(normalize(provider, PROVIDER_STUB));
        this.qdrantUrl = trimTrailingSlash(normalize(qdrantUrl, "http://localhost:6333"));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
    }

    public boolean isQdrantEnabled() {
        return qdrantEnabled;
    }

    public String qdrantUrl() {
        return qdrantUrl;
    }

    /**
     * 确保集合存在：GET 已存在则跳过，否则 PUT 创建（PUT 返回 409 视为已存在）。
     */
    public boolean ensureCollection() {
        if (!qdrantEnabled) {
            log.debug("vector ensureCollection skipped (provider=stub)");
            return false;
        }
        if (collectionReady) {
            return true;
        }
        synchronized (collectionLock) {
            if (collectionReady) {
                return true;
            }
            try {
                HttpResult existing = send("GET", "/collections/" + COLLECTION, null);
                if (existing.status == 200) {
                    collectionReady = true;
                    log.debug("vector collection already exists: {}", COLLECTION);
                    return true;
                }
                String body = "{\"vectors\":{\"size\":" + DIMENSION
                        + ",\"distance\":\"Cosine\"}}";
                HttpResult created = send("PUT", "/collections/" + COLLECTION, body);
                if (created.status == 200 || created.status == 201 || created.status == 409) {
                    collectionReady = true;
                    log.debug("vector collection ready: {} status={}", COLLECTION, created.status);
                    return true;
                }
                log.warn("ensure Qdrant collection failed: status={} body={}",
                        created.status, abbreviate(created.body));
                return false;
            } catch (Exception e) {
                log.warn("ensure Qdrant collection failed: {}", e.toString());
                return false;
            }
        }
    }

    /**
     * 写入/覆盖一个向量点；point id 由业务 id 的确定性 UUID 生成，保证幂等。
     */
    public void upsert(String id, String text, Map<String, Object> payload) {
        if (!qdrantEnabled) {
            log.debug("vector upsert skipped (provider=stub) id={}", id);
            return;
        }
        if (id == null || id.isBlank()) {
            log.warn("vector upsert skipped: blank id");
            return;
        }
        try {
            if (!ensureCollection()) {
                return;
            }
            float[] vector = embeddingService.embed(text);
            String pointId = UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8)).toString();
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("id", pointId);
            point.put("vector", vector);
            point.put("payload", payload == null ? Map.of() : payload);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("points", List.of(point));
            HttpResult result = send(
                    "PUT", "/collections/" + COLLECTION + "/points?wait=true", toJson(body));
            if (result.status < 200 || result.status >= 300) {
                log.warn("vector upsert failed: id={} status={} body={}",
                        id, result.status, abbreviate(result.body));
            } else {
                log.debug("vector upsert ok: id={} pointId={}", id, pointId);
            }
        } catch (Exception e) {
            log.warn("vector upsert failed: id={} error={}", id, e.toString());
        }
    }

    /**
     * 相似检索：返回 score >= 0.35 的前 limit 条结果；stub/unavailable 返回空列表。
     */
    public List<Match> search(String queryText, int limit) {
        if (!qdrantEnabled) {
            log.debug("vector search skipped (provider=stub)");
            return List.of();
        }
        if (queryText == null || queryText.isBlank()) {
            log.debug("vector search skipped: blank query");
            return List.of();
        }
        try {
            if (!ensureCollection()) {
                log.debug("vector search skipped: Qdrant collection not initialized");
                return List.of();
            }
            float[] vector = embeddingService.embed(queryText);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("query", vector);
            body.put("limit", limit <= 0 ? 5 : limit);
            body.put("with_payload", true);
            body.put("score_threshold", SCORE_THRESHOLD);
            HttpResult result = send(
                    "POST", "/collections/" + COLLECTION + "/points/query", toJson(body));
            if (result.status < 200 || result.status >= 300) {
                log.warn("vector search failed: status={} body={}",
                        result.status, abbreviate(result.body));
                return List.of();
            }
            return parseMatches(result.body);
        } catch (Exception e) {
            log.warn("vector search failed: {}", e.toString());
            return List.of();
        }
    }

    public record Match(double score, Map<String, Object> payload) {
    }

    private HttpResult send(String method, String path, String jsonBody) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(qdrantUrl + path))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        if (jsonBody == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        }
        HttpResponse<String> response =
                httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new HttpResult(response.statusCode(), response.body());
    }

    private static List<Match> parseMatches(String body) {
        Object parsed = Json.parse(body);
        if (!(parsed instanceof Map<?, ?> root)) {
            return List.of();
        }
        Object result = root.get("result");
        Object points = null;
        if (result instanceof Map<?, ?> resultMap) {
            points = resultMap.get("points");
        } else if (result instanceof List<?>) {
            points = result;
        }
        if (!(points instanceof List<?> pointList)) {
            return List.of();
        }
        List<Match> matches = new ArrayList<>();
        for (Object item : pointList) {
            if (!(item instanceof Map<?, ?> point)) {
                continue;
            }
            double score = point.get("score") instanceof Number number ? number.doubleValue() : 0d;
            Map<String, Object> payload = new LinkedHashMap<>();
            if (point.get("payload") instanceof Map<?, ?> rawPayload) {
                for (Map.Entry<?, ?> entry : rawPayload.entrySet()) {
                    if (entry.getKey() != null) {
                        payload.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                }
            }
            matches.add(new Match(score, payload));
        }
        return matches;
    }

    private static String normalize(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim();
    }

    private static String trimTrailingSlash(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 300 ? text : text.substring(0, 300) + "...";
    }

    private record HttpResult(int status, String body) {
    }

    private static String toJson(Object value) {
        StringBuilder sb = new StringBuilder();
        writeJson(sb, value);
        return sb.toString();
    }

    private static void writeJson(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String string) {
            writeString(sb, string);
        } else if (value instanceof Float number) {
            if (Float.isFinite(number)) {
                sb.append(number);
            } else {
                sb.append('0');
            }
        } else if (value instanceof Double number) {
            if (Double.isFinite(number)) {
                sb.append(number);
            } else {
                sb.append('0');
            }
        } else if (value instanceof Number number) {
            sb.append(number);
        } else if (value instanceof Boolean bool) {
            sb.append(bool);
        } else if (value instanceof float[] vector) {
            sb.append('[');
            for (int i = 0; i < vector.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                float element = vector[i];
                sb.append(Float.isFinite(element) ? Float.toString(element) : "0");
            }
            sb.append(']');
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeString(sb, String.valueOf(entry.getKey()));
                sb.append(':');
                writeJson(sb, entry.getValue());
            }
            sb.append('}');
        } else if (value instanceof Iterable<?> iterable) {
            sb.append('[');
            boolean first = true;
            for (Object element : iterable) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeJson(sb, element);
            }
            sb.append(']');
        } else {
            writeString(sb, String.valueOf(value));
        }
    }

    private static void writeString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        sb.append('"');
    }

    /**
     * 极简 JSON 解析器，仅用于解析 Qdrant REST 响应。
     */
    private static final class Json {

        private final String text;
        private int pos;

        private Json(String text) {
            this.text = text;
        }

        private static Object parse(String text) {
            if (text == null || text.isBlank()) {
                return null;
            }
            Json parser = new Json(text);
            parser.skipWhitespace();
            Object value = parser.parseValue();
            parser.skipWhitespace();
            return value;
        }

        private void skipWhitespace() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
        }

        private Object parseValue() {
            skipWhitespace();
            if (pos >= text.length()) {
                return null;
            }
            char ch = text.charAt(pos);
            return switch (ch) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            expect('{');
            Map<String, Object> result = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return result;
            }
            while (pos < text.length()) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue();
                result.put(key, value);
                skipWhitespace();
                if (peek('}')) {
                    pos++;
                    return result;
                }
                expect(',');
                skipWhitespace();
            }
            return result;
        }

        private List<Object> parseArray() {
            expect('[');
            List<Object> result = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return result;
            }
            while (pos < text.length()) {
                result.add(parseValue());
                skipWhitespace();
                if (peek(']')) {
                    pos++;
                    return result;
                }
                expect(',');
                skipWhitespace();
            }
            return result;
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < text.length()) {
                char ch = text.charAt(pos++);
                if (ch == '"') {
                    return sb.toString();
                }
                if (ch == '\\' && pos < text.length()) {
                    char escaped = text.charAt(pos++);
                    switch (escaped) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 <= text.length()) {
                                try {
                                    sb.append((char) Integer.parseInt(
                                            text.substring(pos, pos + 4), 16));
                                    pos += 4;
                                } catch (NumberFormatException ignored) {
                                    sb.append("\\u");
                                }
                            }
                        }
                        default -> sb.append(escaped);
                    }
                } else {
                    sb.append(ch);
                }
            }
            return sb.toString();
        }

        private Object parseLiteral(String literal, Object value) {
            if (text.startsWith(literal, pos)) {
                pos += literal.length();
                return value;
            }
            pos++;
            return null;
        }

        private Object parseNumber() {
            int start = pos;
            while (pos < text.length()) {
                char ch = text.charAt(pos);
                if (Character.isDigit(ch) || ch == '-' || ch == '+' || ch == '.'
                        || ch == 'e' || ch == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            if (start == pos) {
                pos++;
                return null;
            }
            String number = text.substring(start, pos);
            try {
                if (number.contains(".") || number.contains("e") || number.contains("E")) {
                    return Double.parseDouble(number);
                }
                return Long.parseLong(number);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private boolean peek(char expected) {
            return pos < text.length() && text.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (pos < text.length() && text.charAt(pos) == expected) {
                pos++;
            }
        }
    }
}
