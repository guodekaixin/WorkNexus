package com.worknexus.api.query;

import com.worknexus.api.auth.RbacService;
import com.worknexus.common.TraceContext;
import com.worknexus.domain.rbac.DeptNode;
import com.worknexus.domain.rbac.OrgTree;
import com.worknexus.pipeline.AuditService;
import com.worknexus.pipeline.agent.ModelGateway;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 自然语言查询服务：把中文问题翻译为受限 DSL，校验后拼参数化 SQL 执行，
 * 强制附加当前用户的数据范围，并写审计 NL_QUERY_RUN。
 */
@Service
public class QueryNlService {

    private static final int QUESTION_MAX_LENGTH = 500;
    private static final int FILTER_MAX_COUNT = 10;
    private static final int AUDIT_PURPOSE_LENGTH = 120;
    private static final String ENTITY_DOCUMENT = "DOCUMENT";
    private static final String ENTITY_TASK = "TASK";
    private static final String METRIC_COUNT = "COUNT";
    private static final String METRIC_SUM = "SUM";
    private static final List<String> COLUMNS = List.of("label", "value");
    private static final Set<String> FILTER_FIELDS = Set.of(
            "doc_type", "status", "category_id", "amount", "created_at", "due_at", "assignee_id");
    private static final Set<String> FILTER_OPS = Set.of("eq", "gte", "lte");
    private static final Set<String> GROUP_FIELDS = Set.of(
            "doc_type", "category_id", "status", "assignee_id");
    private static final String DOCUMENT_FROM =
            " FROM document d LEFT JOIN data_record dr"
                    + " ON dr.document_id = d.id AND dr.is_latest = 1 WHERE 1 = 1";
    private static final String COUNT_AGG = "COUNT(*)";
    private static final String SUM_AGG =
            "COALESCE(SUM(CAST(JSON_UNQUOTE(JSON_EXTRACT(dr.payload,'$.amount'))"
                    + " AS DECIMAL(18,2))), 0)";

    private final JdbcTemplate jdbcTemplate;
    private final RbacService rbacService;
    private final ModelGateway modelGateway;
    private final AuditService auditService;

    public QueryNlService(
            JdbcTemplate jdbcTemplate,
            RbacService rbacService,
            ModelGateway modelGateway,
            AuditService auditService) {
        this.jdbcTemplate = jdbcTemplate;
        this.rbacService = rbacService;
        this.modelGateway = modelGateway;
        this.auditService = auditService;
    }

    /**
     * 校验 DSL 是否落在受限白名单内。
     */
    public static void validate(ModelGateway.QueryDsl dsl) {
        if (dsl == null) {
            throw new IllegalArgumentException("不支持的查询实体");
        }
        String entity = dsl.entity();
        if (!ENTITY_DOCUMENT.equals(entity) && !ENTITY_TASK.equals(entity)) {
            throw new IllegalArgumentException("不支持的查询实体");
        }
        String metric = dsl.metric();
        if (!METRIC_COUNT.equals(metric) && !METRIC_SUM.equals(metric)) {
            throw new IllegalArgumentException("不支持的统计方式");
        }
        if (METRIC_SUM.equals(metric)
                && (!ENTITY_DOCUMENT.equals(entity) || !"amount".equals(dsl.field()))) {
            throw new IllegalArgumentException("SUM 只支持文档金额字段");
        }
        List<ModelGateway.Filter> filters = dsl.filters() == null ? List.of() : dsl.filters();
        if (filters.size() > FILTER_MAX_COUNT) {
            throw new IllegalArgumentException("筛选条件不能超过 10 条");
        }
        for (ModelGateway.Filter filter : filters) {
            if (filter == null
                    || filter.field() == null
                    || !FILTER_FIELDS.contains(filter.field())
                    || filter.op() == null
                    || !FILTER_OPS.contains(filter.op())
                    || filter.value() == null
                    || filter.value().isBlank()) {
                throw new IllegalArgumentException("不支持的筛选条件");
            }
        }
        List<String> groupBy = dsl.groupBy() == null ? List.of() : dsl.groupBy();
        for (String field : groupBy) {
            if (field == null || !GROUP_FIELDS.contains(field)) {
                throw new IllegalArgumentException("不支持的分组字段");
            }
            if (ENTITY_DOCUMENT.equals(entity)
                    && ("status".equals(field) || "assignee_id".equals(field))) {
                throw new IllegalArgumentException("该实体不支持该分组字段");
            }
            if (ENTITY_TASK.equals(entity)
                    && ("doc_type".equals(field) || "category_id".equals(field))) {
                throw new IllegalArgumentException("该实体不支持该分组字段");
            }
        }
    }

    public QueryResult nlQuery(Long userId, String question) {
        if (question == null || question.trim().isEmpty()) {
            throw new IllegalArgumentException("请输入要查询的问题");
        }
        String query = question.trim();
        if (query.length() > QUESTION_MAX_LENGTH) {
            throw new IllegalArgumentException("查询问题不能超过 500 字");
        }
        ModelGateway.QueryDsl dsl =
                modelGateway.translateQuery(query, LocalDate.now().toString());
        validate(dsl);
        Viewer viewer = loadViewer(userId);
        List<Map<String, Object>> rows = ENTITY_TASK.equals(dsl.entity())
                ? queryTasks(viewer, dsl)
                : queryDocuments(viewer, dsl);
        auditService.record(
                userId,
                "NL_QUERY_RUN",
                "NL_QUERY",
                userId,
                "SELF",
                truncate(query, AUDIT_PURPOSE_LENGTH),
                null);
        String traceId = TraceContext.current();
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "");
        }
        return new QueryResult(dsl, COLUMNS, rows, rows.size(), traceId);
    }

    private Viewer loadViewer(Long userId) {
        boolean top = false;
        RbacService.UserAccess access = rbacService.loadAccess(userId);
        if (access != null) {
            top = RbacService.TIER_TOP.equals(access.tier());
        }
        List<Long> deptRows = jdbcTemplate.query(
                "SELECT dept_id FROM `user` WHERE id = ?",
                (rs, rowNum) -> rs.getObject("dept_id", Long.class),
                userId);
        Long deptId = deptRows.isEmpty() ? null : deptRows.get(0);
        List<DeptNode> nodes = jdbcTemplate.query(
                "SELECT id, parent_id, name FROM dept",
                (rs, rowNum) -> new DeptNode(
                        rs.getObject("id", Long.class),
                        rs.getObject("parent_id", Long.class),
                        rs.getString("name")));
        Set<Long> subtree = new OrgTree(nodes).subtreeIds(deptId);
        return new Viewer(userId, top, subtree);
    }

    private List<Map<String, Object>> queryDocuments(
            Viewer viewer, ModelGateway.QueryDsl dsl) {
        boolean sum = METRIC_SUM.equals(dsl.metric());
        List<ModelGateway.Filter> filters = dsl.filters() == null ? List.of() : dsl.filters();
        boolean hasAmountFilter = filters.stream()
                .anyMatch(filter -> "amount".equals(filter.field()));
        List<String> groupBy = dsl.groupBy() == null ? List.of() : dsl.groupBy();
        String groupField = groupBy.isEmpty() ? null : groupBy.get(0);
        String agg = sum ? SUM_AGG : COUNT_AGG;

        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT ");
        if (groupField == null) {
            sql.append(agg).append(" AS value");
        } else {
            sql.append(documentGroupExpr(groupField)).append(" AS label, ")
                    .append(agg).append(" AS value");
        }
        sql.append(DOCUMENT_FROM);
        if (!viewer.top()) {
            sql.append(" AND (");
            if (!viewer.subtree().isEmpty()) {
                sql.append("d.biz_dept_id IN (");
                int index = 0;
                for (Long deptId : viewer.subtree()) {
                    if (index++ > 0) {
                        sql.append(", ");
                    }
                    sql.append('?');
                    args.add(deptId);
                }
                sql.append(") OR ");
            }
            sql.append("EXISTS (SELECT 1 FROM file_asset fa WHERE fa.id = d.file_asset_id")
                    .append(" AND fa.uploader_id = ?) OR EXISTS (SELECT 1 FROM document_acl a")
                    .append(" WHERE a.document_id = d.id AND a.user_id = ?")
                    .append(" AND a.status = 'ACTIVE'")
                    .append(" AND (a.expires_at IS NULL OR a.expires_at > NOW())))");
            args.add(viewer.userId());
            args.add(viewer.userId());
        }
        if (sum || hasAmountFilter) {
            sql.append(" AND dr.payload IS NOT NULL")
                    .append(" AND JSON_EXTRACT(dr.payload, '$.amount') IS NOT NULL");
        }
        for (ModelGateway.Filter filter : filters) {
            appendDocumentFilter(sql, args, filter);
        }
        if (groupField != null) {
            String groupExpr = documentGroupExpr(groupField);
            sql.append(" GROUP BY ").append(groupExpr)
                    .append(" ORDER BY value DESC, label ASC");
        }
        String finalSql = sql.toString();
        if (groupField == null) {
            return jdbcTemplate.query(finalSql,
                    (rs, rowNum) -> row("合计", aggregateValue(rs, sum)),
                    args.toArray());
        }
        return jdbcTemplate.query(finalSql,
                (rs, rowNum) -> row(displayLabel(rs.getString("label"), groupField),
                        aggregateValue(rs, sum)),
                args.toArray());
    }

    private static String documentGroupExpr(String field) {
        return "category_id".equals(field) ? "d.category_id" : "d.doc_type";
    }

    private static void appendDocumentFilter(
            StringBuilder sql, List<Object> args, ModelGateway.Filter filter) {
        String field = filter.field();
        String op = filter.op();
        String value = filter.value().trim();
        switch (field) {
            case "doc_type" -> {
                requireEq(op);
                sql.append(" AND d.doc_type = ?");
                args.add(value);
            }
            case "status" -> {
                requireEq(op);
                sql.append(" AND d.status = ?");
                args.add(value);
            }
            case "category_id" -> {
                requireEq(op);
                sql.append(" AND d.category_id = ?");
                args.add(parseLong(value, "category_id 必须为数字"));
            }
            case "amount" -> {
                String operator = sqlOperator(op);
                sql.append(" AND CAST(JSON_UNQUOTE(JSON_EXTRACT(dr.payload, '$.amount'))")
                        .append(" AS DECIMAL(18,2)) ").append(operator).append(" ?");
                args.add(parseBigDecimal(value, "amount 必须为数字"));
            }
            case "created_at" -> {
                if ("gte".equals(op)) {
                    sql.append(" AND d.created_at >= ?");
                    args.add(value + " 00:00:00");
                } else if ("lte".equals(op)) {
                    sql.append(" AND d.created_at <= ?");
                    args.add(value + " 23:59:59");
                } else {
                    throw new IllegalArgumentException("不支持的筛选条件");
                }
            }
            case "due_at", "assignee_id" -> throw new IllegalArgumentException("该实体不支持该筛选字段");
            default -> throw new IllegalArgumentException("不支持的筛选条件");
        }
    }

    private List<Map<String, Object>> queryTasks(Viewer viewer, ModelGateway.QueryDsl dsl) {
        List<ModelGateway.Filter> filters = dsl.filters() == null ? List.of() : dsl.filters();
        List<String> groupBy = dsl.groupBy() == null ? List.of() : dsl.groupBy();
        String groupField = groupBy.isEmpty() ? null : groupBy.get(0);

        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT ");
        if (groupField == null) {
            sql.append(COUNT_AGG).append(" AS value");
        } else {
            sql.append(taskGroupExpr(groupField)).append(" AS label, ")
                    .append(COUNT_AGG).append(" AS value");
        }
        sql.append(" FROM task_assignment a WHERE 1 = 1");
        if (!viewer.top()) {
            sql.append(" AND a.assignee_id = ?");
            args.add(viewer.userId());
        }
        for (ModelGateway.Filter filter : filters) {
            appendTaskFilter(sql, args, filter);
        }
        if (groupField != null) {
            sql.append(" GROUP BY ").append(taskGroupExpr(groupField))
                    .append(" ORDER BY value DESC, label ASC");
        }
        String finalSql = sql.toString();
        if (groupField == null) {
            return jdbcTemplate.query(finalSql,
                    (rs, rowNum) -> row("合计", rs.getLong("value")),
                    args.toArray());
        }
        return jdbcTemplate.query(finalSql,
                (rs, rowNum) -> row(displayLabel(rs.getString("label"), groupField),
                        rs.getLong("value")),
                args.toArray());
    }

    private static String taskGroupExpr(String field) {
        return "assignee_id".equals(field) ? "a.assignee_id" : "a.status";
    }

    private static void appendTaskFilter(
            StringBuilder sql, List<Object> args, ModelGateway.Filter filter) {
        String field = filter.field();
        String op = filter.op();
        String value = filter.value().trim();
        switch (field) {
            case "status" -> {
                requireEq(op);
                sql.append(" AND a.status = ?");
                args.add(value);
            }
            case "assignee_id" -> {
                requireEq(op);
                sql.append(" AND a.assignee_id = ?");
                args.add(parseLong(value, "assignee_id 必须为数字"));
            }
            case "due_at" -> {
                if ("gte".equals(op)) {
                    sql.append(" AND a.due_at >= ?");
                    args.add(value + " 00:00:00");
                } else if ("lte".equals(op)) {
                    sql.append(" AND a.due_at <= ?");
                    args.add(value + " 23:59:59");
                } else {
                    throw new IllegalArgumentException("不支持的筛选条件");
                }
            }
            default -> throw new IllegalArgumentException("该实体不支持该筛选字段");
        }
    }

    private static void requireEq(String op) {
        if (!"eq".equals(op)) {
            throw new IllegalArgumentException("不支持的筛选条件");
        }
    }

    private static String sqlOperator(String op) {
        return switch (op) {
            case "eq" -> "=";
            case "gte" -> ">=";
            case "lte" -> "<=";
            default -> throw new IllegalArgumentException("不支持的筛选条件");
        };
    }

    private static long parseLong(String value, String message) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(message);
        }
    }

    private static BigDecimal parseBigDecimal(String value, String message) {
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(message);
        }
    }

    private static Number aggregateValue(ResultSet rs, boolean sum) throws SQLException {
        if (!sum) {
            return rs.getLong("value");
        }
        BigDecimal value = rs.getBigDecimal("value");
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String displayLabel(String label, String groupField) {
        if (label != null) {
            return label;
        }
        return "assignee_id".equals(groupField) ? "未分配" : "未分类";
    }

    private static Map<String, Object> row(String label, Number value) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("label", label);
        row.put("value", value);
        return row;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private record Viewer(Long userId, boolean top, Set<Long> subtree) {
    }

    public record QueryResult(
            ModelGateway.QueryDsl dsl,
            List<String> columns,
            List<Map<String, Object>> rows,
            int rowCount,
            String traceId) {
    }
}
