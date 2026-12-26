package com.worknexus.pipeline.agent;

import com.worknexus.domain.agent.AgentPlan;
import com.worknexus.domain.agent.Thought;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 离线确定性模型网关桩：不联网、不依赖任何密钥，按固定工具顺序轮换生成 plan/thought；
 * 分类兜底按 docType 关键词在 category.name 中做包含匹配，命中置信度固定 0.75。
 */
public class StubModelGateway implements ModelGateway {

    public static final int DEFAULT_MAX_STEPS = 8;
    public static final double CLASSIFY_CONFIDENCE = 0.75;

    private static final List<String> DEFAULT_ROTATION = List.of(
            "parse_strategy", "ocr_region", "segment_document", "assemble_structure",
            "validate_lossless", "refetch_or_reparse", "search_similar_docs",
            "query_category_tree", "query_db_snapshot", "apply_patch",
            "lookup_user_or_dept", "propose_archive", "notify_owner",
            "escalate_to_human", "create_task_draft");

    private static final Pattern STEP_PATTERN = Pattern.compile("step=(\\d+)");
    private static final Pattern SEGMENT_SPLIT_PATTERN = Pattern.compile("[\\r\\n；;]+");
    private static final Pattern LIST_PREFIX_PATTERN =
            Pattern.compile("^(?:[（(]\\d+[）)]|\\d+[.、)）]|[-*])\\s*");
    private static final Pattern DATE_HINT_PATTERN = Pattern.compile("(\\d{1,2})月(\\d{1,2})日");
    private static final Pattern RELATIVE_HINT_PATTERN =
            Pattern.compile("今天|明天|后天|本周[一二三四五六日天]|下周[一二三四五六日天]|本月底|月底");
    private static final int TASK_TITLE_MAX_LENGTH = 40;
    public static final int TASK_DRAFT_MAX_ITEMS = 50;

    private final JdbcTemplate jdbcTemplate;

    public StubModelGateway(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public AgentPlan plan(String prompt, List<String> toolDescriptors) {
        List<String> rotation = rotationFromDescriptors(toolDescriptors);
        List<String> steps = new ArrayList<>();
        for (int i = 0; i < DEFAULT_MAX_STEPS; i++) {
            steps.add(rotation.get(i % rotation.size()));
        }
        return new AgentPlan(DEFAULT_MAX_STEPS, steps);
    }

    @Override
    public Thought think(String context) {
        int step = parseStep(context);
        String toolName = DEFAULT_ROTATION.get(Math.floorMod(step, DEFAULT_ROTATION.size()));
        String argsJson = "{\"step\":" + step + "}";
        return new Thought(toolName, argsJson);
    }

    private List<String> rotationFromDescriptors(List<String> toolDescriptors) {
        if (toolDescriptors == null || toolDescriptors.isEmpty()) {
            return DEFAULT_ROTATION;
        }
        List<String> names = new ArrayList<>();
        for (String descriptor : toolDescriptors) {
            if (descriptor == null || descriptor.isBlank()) {
                continue;
            }
            int colon = descriptor.indexOf(':');
            String name = colon >= 0 ? descriptor.substring(0, colon) : descriptor;
            name = name.trim();
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return names.isEmpty() ? DEFAULT_ROTATION : List.copyOf(names);
    }

    @Override
    public ClassifyResult classify(String prompt, String docType) {
        if (docType == null || docType.isBlank()) {
            return new ClassifyResult(null, 0.0, null);
        }
        for (String keyword : keywords(docType)) {
            List<CategoryRow> rows = jdbcTemplate.query(
                    "SELECT id, name FROM category WHERE name LIKE CONCAT('%', ?, '%') "
                            + "ORDER BY sort ASC, id ASC",
                    (rs, rowNum) -> new CategoryRow(rs.getLong("id"), rs.getString("name")),
                    keyword);
            if (!rows.isEmpty()) {
                CategoryRow row = rows.get(0);
                String reason = "keyword=" + keyword + ",category=" + row.name();
                return new ClassifyResult(row.id(), CLASSIFY_CONFIDENCE, reason);
            }
        }
        return new ClassifyResult(null, 0.0, null);
    }

    @Override
    public List<TaskItemDraft> extractTaskItems(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            throw new IllegalArgumentException("没有识别到可用的任务项");
        }
        List<TaskItemDraft> items = new ArrayList<>();
        for (String rawSegment : SEGMENT_SPLIT_PATTERN.split(rawText)) {
            if (items.size() >= TASK_DRAFT_MAX_ITEMS) {
                break;
            }
            String segment = rawSegment.trim();
            segment = LIST_PREFIX_PATTERN.matcher(segment).replaceFirst("").trim();
            if (segment.isEmpty()) {
                continue;
            }
            String title = segment.length() > TASK_TITLE_MAX_LENGTH
                    ? segment.substring(0, TASK_TITLE_MAX_LENGTH)
                    : segment;
            items.add(new TaskItemDraft(title, segment, dueHint(segment)));
        }
        if (items.isEmpty()) {
            throw new IllegalArgumentException("没有识别到可用的任务项");
        }
        return items;
    }

    @Override
    public RagAnswer answerWithCitations(String question, List<String> contexts) {
        if (contexts == null || contexts.isEmpty()) {
            return new RagAnswer("没有找到你有权限查看的相关资料。", List.of());
        }
        StringBuilder answer = new StringBuilder("根据资料整理：");
        List<Integer> cited = new ArrayList<>();
        for (int i = 0; i < contexts.size(); i++) {
            String context = contexts.get(i) == null ? "" : contexts.get(i);
            String excerpt = context.length() > 80 ? context.substring(0, 80) : context;
            answer.append('\n').append('[').append(i + 1).append("] ").append(excerpt);
            cited.add(i + 1);
        }
        return new RagAnswer(answer.toString(), cited);
    }

    @Override
    public QueryDsl translateQuery(String question, String today) {
        if (question == null || question.isBlank()) {
            return new QueryDsl("DOCUMENT", "COUNT", null, List.of(), List.of());
        }
        String text = question;
        boolean task = text.contains("任务") || text.contains("待办");
        if (task) {
            List<Filter> filters = new ArrayList<>();
            if (text.contains("未完成") || text.contains("待办")) {
                filters.add(new Filter("status", "eq", "TODO"));
            }
            if (text.contains("进行中")) {
                filters.add(new Filter("status", "eq", "DOING"));
            }
            if (text.contains("已完成")) {
                filters.add(new Filter("status", "eq", "DONE"));
            }
            if (text.contains("阻塞")) {
                filters.add(new Filter("status", "eq", "BLOCKED"));
            }
            if (text.contains("本月")) {
                addDateRange(filters, "due_at", LocalDate.parse(today));
            }
            List<String> groupBy = new ArrayList<>();
            if (text.contains("按状态") || text.contains("各状态")) {
                groupBy.add("status");
            }
            if (text.contains("按人") || text.contains("各人")) {
                groupBy.add("assignee_id");
            }
            return new QueryDsl("TASK", "COUNT", null, filters, groupBy);
        }

        boolean sum = text.contains("总金额") || text.contains("金额合计")
                || text.contains("总额") || text.contains("金额");
        String metric = sum ? "SUM" : "COUNT";
        String field = sum ? "amount" : null;
        List<Filter> filters = new ArrayList<>();
        for (String docType : List.of("周报", "报销单", "合同", "发票", "验收单")) {
            if (text.contains(docType)) {
                filters.add(new Filter("doc_type", "eq", docType));
                break;
            }
        }
        if (text.contains("已归档") || text.contains("归档")) {
            filters.add(new Filter("status", "eq", "ARCHIVED"));
        }
        if (text.contains("失败")) {
            filters.add(new Filter("status", "eq", "FAILED"));
        }
        LocalDate todayDate = LocalDate.parse(today);
        if (text.contains("本月")) {
            addDateRange(filters, "created_at", todayDate);
        }
        if (text.contains("上月")) {
            addDateRange(filters, "created_at", todayDate.minusMonths(1));
        }
        List<String> groupBy = new ArrayList<>();
        if (text.contains("各类型") || text.contains("按类型") || text.contains("每种类型")) {
            groupBy.add("doc_type");
        }
        if (text.contains("按分类")) {
            groupBy.add("category_id");
        }
        return new QueryDsl("DOCUMENT", metric, field, filters, groupBy);
    }

    private static void addDateRange(List<Filter> filters, String field, LocalDate anyDayInMonth) {
        YearMonth month = YearMonth.from(anyDayInMonth);
        DateTimeFormatter formatter = DateTimeFormatter.ISO_LOCAL_DATE;
        filters.add(new Filter(field, "gte", month.atDay(1).format(formatter)));
        filters.add(new Filter(field, "lte", month.atEndOfMonth().format(formatter)));
    }

    private String dueHint(String segment) {
        Matcher dateMatcher = DATE_HINT_PATTERN.matcher(segment);
        if (dateMatcher.find()) {
            return dateMatcher.group();
        }
        Matcher relativeMatcher = RELATIVE_HINT_PATTERN.matcher(segment);
        if (relativeMatcher.find()) {
            return relativeMatcher.group();
        }
        return null;
    }

    private List<String> keywords(String docType) {
        String trimmed = docType.trim();
        Set<String> candidates = new LinkedHashSet<>();
        candidates.add(trimmed);
        if (trimmed.length() > 1 && trimmed.endsWith("表")) {
            candidates.add(trimmed.substring(0, trimmed.length() - 1));
        }
        return List.copyOf(candidates);
    }

    private record CategoryRow(Long id, String name) {
    }

    private int parseStep(String context) {
        if (context == null) {
            return 0;
        }
        Matcher matcher = STEP_PATTERN.matcher(context);
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }
}
