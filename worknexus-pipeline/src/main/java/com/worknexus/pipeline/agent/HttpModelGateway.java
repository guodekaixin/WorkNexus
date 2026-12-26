package com.worknexus.pipeline.agent;

import com.worknexus.domain.agent.AgentPlan;
import com.worknexus.domain.agent.Thought;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/**
 * 真实 DeepSeek（OpenAI 兼容 /chat/completions）模型网关。
 *
 * <p>plan/think 使用 model-large，classify 使用 model-small；response_format=json_object、
 * temperature=0。任何解析失败、网络异常或越界结果都回退到离线桩行为或空分类结果。
 */
public class HttpModelGateway implements ModelGateway {

    private static final List<String> TOOL_WHITELIST = List.of(
            "parse_strategy", "ocr_region", "segment_document", "assemble_structure",
            "validate_lossless", "refetch_or_reparse", "search_similar_docs",
            "query_category_tree", "query_db_snapshot", "apply_patch",
            "lookup_user_or_dept", "propose_archive", "notify_owner",
            "escalate_to_human", "create_task_draft");

    private final RestClient restClient;
    private final String modelLarge;
    private final String modelSmall;
    private final JdbcTemplate jdbcTemplate;
    private final StubModelGateway fallbackGateway;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public HttpModelGateway(
            String baseUrl,
            String apiKey,
            String modelLarge,
            String modelSmall,
            JdbcTemplate jdbcTemplate) {
        String normalizedBaseUrl = normalizeBaseUrl(baseUrl);
        this.restClient = RestClient.builder()
                .baseUrl(normalizedBaseUrl)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + (apiKey == null ? "" : apiKey))
                .build();
        this.modelLarge = modelLarge;
        this.modelSmall = modelSmall;
        this.jdbcTemplate = jdbcTemplate;
        this.fallbackGateway = new StubModelGateway(jdbcTemplate);
    }

    @Override
    public AgentPlan plan(String prompt, List<String> toolDescriptors) {
        Map<String, Object> parsed = chatForJson(modelLarge,
                "You are WorkNexus planning model. Respond with strict JSON only: "
                        + "{\"maxSteps\":8,\"steps\":[\"tool_name\"]}. "
                        + "Every step must be chosen from the provided tool names.",
                prompt + "\nAvailable tools:\n"
                        + (toolDescriptors == null ? "" : String.join("\n", toolDescriptors)));
        if (parsed == null) {
            return fallbackGateway.plan(prompt, toolDescriptors);
        }
        int maxSteps = asInt(parsed.get("maxSteps"), StubModelGateway.DEFAULT_MAX_STEPS);
        Object rawSteps = parsed.get("steps");
        if (!(rawSteps instanceof List<?> stepList)) {
            return fallbackGateway.plan(prompt, toolDescriptors);
        }
        Set<String> allowed = toolNames(toolDescriptors);
        List<String> steps = new ArrayList<>();
        for (Object item : stepList) {
            if (item instanceof String name && allowed.contains(name.trim())) {
                steps.add(name.trim());
            }
        }
        return new AgentPlan(maxSteps, steps);
    }

    @Override
    public Thought think(String context) {
        Map<String, Object> parsed = chatForJson(modelLarge,
                "You are WorkNexus ReAct model. Respond with strict JSON only: "
                        + "{\"toolName\":\"...\",\"argsJson\":\"...\"}. "
                        + "toolName must be one of: " + String.join(", ", TOOL_WHITELIST),
                context == null ? "" : context);
        if (parsed == null) {
            return fallbackGateway.think(context);
        }
        Object rawToolName = parsed.get("toolName");
        if (!(rawToolName instanceof String toolName) || !TOOL_WHITELIST.contains(toolName.trim())) {
            return fallbackGateway.think(context);
        }
        Object rawArgs = parsed.get("argsJson");
        String argsJson;
        if (rawArgs instanceof String text) {
            argsJson = text;
        } else if (rawArgs != null) {
            argsJson = objectMapper.writeValueAsString(rawArgs);
        } else {
            argsJson = "{}";
        }
        return new Thought(toolName.trim(), argsJson);
    }

    @Override
    public ClassifyResult classify(String prompt, String docType) {
        Map<String, Object> parsed = chatForJson(modelSmall,
                "You are WorkNexus classification model. Respond with strict JSON only: "
                        + "{\"categoryId\":<number>,\"confidence\":<0..1>,\"reason\":\"...\"}.",
                "docType=" + docType + "\n" + (prompt == null ? "" : prompt));
        if (parsed == null) {
            return new ClassifyResult(null, 0.0, null);
        }
        Object rawCategoryId = parsed.get("categoryId");
        if (!(rawCategoryId instanceof Number categoryNumber)) {
            return new ClassifyResult(null, 0.0, null);
        }
        long categoryId = categoryNumber.longValue();
        if (categoryNumber.doubleValue() != (double) categoryId) {
            return new ClassifyResult(null, 0.0, null);
        }
        double confidence = asDouble(parsed.get("confidence"), 0.0);
        if (confidence > 1.0) {
            confidence = 1.0;
        }
        if (confidence <= 0.0 || !categoryExists(categoryId)) {
            return new ClassifyResult(null, 0.0, null);
        }
        Object rawReason = parsed.get("reason");
        String reason = rawReason instanceof String text ? text : null;
        return new ClassifyResult(categoryId, confidence, reason);
    }

    @Override
    public List<TaskItemDraft> extractTaskItems(String rawText) {
        List<TaskItemDraft> items = extractTaskItemsViaModel(rawText);
        if (items != null && !items.isEmpty()) {
            return items;
        }
        return fallbackGateway.extractTaskItems(rawText);
    }

    @Override
    public RagAnswer answerWithCitations(String question, List<String> contexts) {
        try {
            RagAnswer answer = answerWithCitationsViaModel(question, contexts);
            if (answer != null) {
                return answer;
            }
        } catch (RuntimeException ex) {
            // fall through to stub behavior
        }
        return fallbackGateway.answerWithCitations(question, contexts);
    }

    @Override
    public QueryDsl translateQuery(String question, String today) {
        try {
            QueryDsl dsl = translateQueryViaModel(question, today);
            if (dsl != null && dsl.entity() != null && !dsl.entity().isBlank()) {
                return dsl;
            }
        } catch (RuntimeException ex) {
            // fall through to stub behavior
        }
        return fallbackGateway.translateQuery(question, today);
    }

    private QueryDsl translateQueryViaModel(String question, String today) {
        String systemPrompt = "你是 WorkNexus 自然语言查询解析模型。把用户的中文查数问题转换为受限查询 DSL，"
                + "只输出严格 JSON："
                + "{\"entity\":\"\",\"metric\":\"\",\"field\":null,"
                + "\"filters\":[{\"field\":\"\",\"op\":\"\",\"value\":\"\"}],\"groupBy\":[]}。"
                + "entity 只能是 DOCUMENT 或 TASK；metric 只能是 COUNT 或 SUM；"
                + "field 仅 metric=SUM 时为 amount，其余为 null；"
                + "filters 的 field 白名单为 doc_type、status、category_id、amount、created_at、due_at、assignee_id，"
                + "op 只能是 eq、gte、lte；groupBy 只能是 doc_type、category_id、status、assignee_id；"
                + "今天是 " + (today == null ? "" : today) + "。";
        Map<String, Object> parsed = chatForJson(
                modelSmall, systemPrompt, question == null ? "" : question);
        if (parsed == null) {
            return null;
        }
        String entity = asTrimmedString(parsed.get("entity"));
        if (entity == null || entity.isEmpty()) {
            return null;
        }
        String metric = asTrimmedString(parsed.get("metric"));
        if (metric != null && metric.isEmpty()) {
            metric = null;
        }
        String field = asTrimmedString(parsed.get("field"));
        if (field != null && field.isEmpty()) {
            field = null;
        }
        List<Filter> filters = new ArrayList<>();
        Object rawFilters = parsed.get("filters");
        if (rawFilters instanceof List<?> filterRows) {
            for (Object item : filterRows) {
                Map<String, Object> row = asMap(item);
                if (row == null) {
                    continue;
                }
                String filterField = asTrimmedString(row.get("field"));
                String filterOp = asTrimmedString(row.get("op"));
                Object rawValue = row.get("value");
                String filterValue = rawValue == null ? "" : String.valueOf(rawValue).trim();
                filters.add(new Filter(
                        filterField == null ? "" : filterField,
                        filterOp == null ? "" : filterOp,
                        filterValue));
            }
        }
        List<String> groupBy = new ArrayList<>();
        Object rawGroupBy = parsed.get("groupBy");
        if (rawGroupBy instanceof List<?> groupRows) {
            for (Object item : groupRows) {
                if (item == null) {
                    continue;
                }
                String group = String.valueOf(item).trim();
                if (!group.isEmpty()) {
                    groupBy.add(group);
                }
            }
        }
        return new QueryDsl(entity, metric, field, filters, groupBy);
    }

    private static String asTrimmedString(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof String text ? text.trim() : String.valueOf(value).trim();
    }

    private RagAnswer answerWithCitationsViaModel(String question, List<String> contexts) {
        StringBuilder userPrompt = new StringBuilder("问题：");
        userPrompt.append(question == null ? "" : question).append("\n资料：");
        List<String> safeContexts = contexts == null ? List.of() : contexts;
        for (int i = 0; i < safeContexts.size(); i++) {
            String context = safeContexts.get(i) == null ? "" : safeContexts.get(i);
            String excerpt = context.length() > 300 ? context.substring(0, 300) : context;
            userPrompt.append('\n').append(i + 1).append(". ").append(excerpt);
        }
        Map<String, Object> parsed = chatForJson(modelLarge,
                "只根据给定资料回答，不得编造；回答里用 [编号] 标注引用；只输出严格 JSON："
                        + "{\"answer\":\"...\",\"cited\":[1,2]}",
                userPrompt.toString());
        if (parsed == null) {
            return null;
        }
        Object rawAnswer = parsed.get("answer");
        if (!(rawAnswer instanceof String answer) || answer.isBlank()) {
            return null;
        }
        List<Integer> cited = new ArrayList<>();
        Object rawCited = parsed.get("cited");
        if (rawCited instanceof List<?> values) {
            int max = safeContexts.size();
            for (Object value : values) {
                if (!(value instanceof Number number)) {
                    continue;
                }
                double asDouble = number.doubleValue();
                if (asDouble != Math.rint(asDouble)) {
                    continue;
                }
                int index = number.intValue();
                if (index >= 1 && index <= max) {
                    cited.add(index);
                }
            }
        }
        return new RagAnswer(answer, cited);
    }

    private List<TaskItemDraft> extractTaskItemsViaModel(String rawText) {
        try {
            Map<String, Object> parsed = chatForJson(modelSmall,
                    "You are WorkNexus task breakdown model. Respond with strict JSON only: "
                            + "{\"items\":[{\"title\":\"\",\"description\":\"\",\"dueHint\":\"\"}]}. "
                            + "Split the user's work arrangement into task items; dueHint may be empty.",
                    rawText == null ? "" : rawText);
            if (parsed == null) {
                return null;
            }
            Object rawItems = parsed.get("items");
            if (!(rawItems instanceof List<?> rows)) {
                return null;
            }
            List<TaskItemDraft> items = new ArrayList<>();
            int limit = Math.min(rows.size(), StubModelGateway.TASK_DRAFT_MAX_ITEMS);
            for (int i = 0; i < limit; i++) {
                Map<String, Object> row = asMap(rows.get(i));
                if (row == null) {
                    continue;
                }
                Object rawTitle = row.get("title");
                String title = rawTitle instanceof String text ? text.trim() : "";
                if (title.isEmpty()) {
                    continue;
                }
                Object rawDescription = row.get("description");
                String description = rawDescription instanceof String text ? text.trim() : "";
                Object rawDueHint = row.get("dueHint");
                String dueHint = rawDueHint instanceof String text && !text.isBlank()
                        ? text.trim()
                        : null;
                items.add(new TaskItemDraft(title, description, dueHint));
            }
            return items;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private boolean categoryExists(long categoryId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM category WHERE id = ?", Integer.class, categoryId);
        return count != null && count > 0;
    }

    private Map<String, Object> chatForJson(String model, String systemPrompt, String userPrompt) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model == null ? "" : model);
            body.put("messages", List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", userPrompt)));
            body.put("response_format", Map.of("type", "json_object"));
            body.put("temperature", 0);
            String requestJson = objectMapper.writeValueAsString(body);

            String response = restClient.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestJson)
                    .retrieve()
                    .body(String.class);
            return extractContentObject(response);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private Map<String, Object> extractContentObject(String response) {
        if (response == null || response.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> root = asMap(objectMapper.readValue(response, Object.class));
            if (root == null) {
                return null;
            }
            List<?> choices = asList(root.get("choices"));
            if (choices == null || choices.isEmpty()) {
                return null;
            }
            Map<String, Object> firstChoice = asMap(choices.get(0));
            if (firstChoice == null) {
                return null;
            }
            Map<String, Object> message = asMap(firstChoice.get("message"));
            if (message == null) {
                return null;
            }
            Object content = message.get("content");
            if (!(content instanceof String text) || text.isBlank()) {
                return null;
            }
            return asMap(objectMapper.readValue(text, Object.class));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Set<String> toolNames(List<String> toolDescriptors) {
        Set<String> names = new LinkedHashSet<>();
        if (toolDescriptors == null) {
            return names;
        }
        for (String descriptor : toolDescriptors) {
            if (descriptor == null || descriptor.isBlank()) {
                continue;
            }
            int colon = descriptor.indexOf(':');
            String name = (colon >= 0 ? descriptor.substring(0, colon) : descriptor).trim();
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return names;
    }

    private static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null) {
            return "";
        }
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private static List<?> asList(Object value) {
        return value instanceof List<?> list ? list : null;
    }

    private static int asInt(Object value, int defaultValue) {
        return value instanceof Number number ? number.intValue() : defaultValue;
    }

    private static double asDouble(Object value, double defaultValue) {
        return value instanceof Number number ? number.doubleValue() : defaultValue;
    }
}
