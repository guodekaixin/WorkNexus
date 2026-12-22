package com.worknexus.pipeline.agent.tool;

import com.worknexus.infra.vector.VectorStoreService;
import com.worknexus.pipeline.agent.AgentTool;
import java.util.List;
import java.util.Map;

/**
 * search_similar_docs：检索同类历史文档与经验案例（向量检索，默认离线 stub 返回空结果）。
 */
public class SearchSimilarDocsTool implements AgentTool {

    private static final String LEGACY_EMPTY_RESULT =
            "{\"tool\":\"search_similar_docs\",\"matches\":0,\"status\":\"OK\"}";

    private final VectorStoreService vectorStoreService;

    public SearchSimilarDocsTool(VectorStoreService vectorStoreService) {
        this.vectorStoreService = vectorStoreService;
    }

    @Override
    public String name() {
        return "search_similar_docs";
    }

    @Override
    public String description() {
        return "检索同类历史文档与经验案例";
    }

    @Override
    public String execute(String argsJson) {
        try {
            String text = firstNonBlank(
                    extractString(argsJson, "text"),
                    extractString(argsJson, "docType"),
                    extractString(argsJson, "doc_type"),
                    extractString(argsJson, "normalizedText"),
                    extractString(argsJson, "normalized_text"));
            List<VectorStoreService.Match> matches = vectorStoreService == null
                    ? List.of()
                    : vectorStoreService.search(text, 5);
            StringBuilder sb = new StringBuilder();
            sb.append("{\"tool\":\"search_similar_docs\",\"matches\":")
                    .append(matches.size())
                    .append(",\"items\":[");
            for (int i = 0; i < matches.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                VectorStoreService.Match match = matches.get(i);
                sb.append("{\"score\":");
                double score = match.score();
                sb.append(Double.isFinite(score) ? Double.toString(score) : "0.0");
                sb.append(",\"payload\":");
                writeJson(sb, match.payload());
                sb.append('}');
            }
            sb.append("],\"status\":\"OK\"}");
            return sb.toString();
        } catch (Exception e) {
            return LEGACY_EMPTY_RESULT;
        }
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return null;
    }

    private static String extractString(Object argsJson, String key) {
        if (argsJson == null) {
            return null;
        }
        String json = argsJson.toString();
        String needle = "\"" + key + "\"";
        int from = 0;
        while (true) {
            int idx = json.indexOf(needle, from);
            if (idx < 0) {
                return null;
            }
            int cursor = idx + needle.length();
            while (cursor < json.length() && Character.isWhitespace(json.charAt(cursor))) {
                cursor++;
            }
            if (cursor < json.length() && json.charAt(cursor) == ':') {
                cursor++;
                while (cursor < json.length() && Character.isWhitespace(json.charAt(cursor))) {
                    cursor++;
                }
                if (cursor < json.length() && json.charAt(cursor) == '"') {
                    return readString(json, cursor + 1);
                }
            }
            from = idx + needle.length();
        }
    }

    private static String readString(String json, int start) {
        StringBuilder sb = new StringBuilder();
        int i = start;
        while (i < json.length()) {
            char ch = json.charAt(i++);
            if (ch == '"') {
                return sb.toString();
            }
            if (ch == '\\' && i < json.length()) {
                char escaped = json.charAt(i++);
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
                        if (i + 4 <= json.length()) {
                            try {
                                sb.append((char) Integer.parseInt(
                                        json.substring(i, i + 4), 16));
                                i += 4;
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

    private static void writeJson(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String string) {
            writeString(sb, string);
        } else if (value instanceof Number || value instanceof Boolean) {
            sb.append(value);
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
}
