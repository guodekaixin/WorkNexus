package com.worknexus.api.mcp;

import com.worknexus.common.TraceContext;
import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.state.PipelineCode;
import com.worknexus.infra.imports.DocumentImportedRecorder;
import com.worknexus.infra.imports.ImportRepository;
import com.worknexus.infra.imports.ImportService;
import com.worknexus.pipeline.task.TaskService;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

/**
 * MCP Server 端点（JSON-RPC 2.0 子集）：POST /mcp。
 *
 * <p>外放三个工具：submit_import / query_documents / create_task_draft。
 */
@RestController
@RequestMapping("/mcp")
@Import({ImportService.class, ImportRepository.class, DocumentImportedRecorder.class, TaskService.class})
public class McpController {

    private static final String PROTOCOL_VERSION = "2024-11-05";
    private static final int DEFAULT_QUERY_LIMIT = 10;
    private static final int MAX_QUERY_LIMIT = 50;

    private final JdbcTemplate jdbcTemplate;
    private final ImportService importService;
    private final TaskService taskService;
    private final ObjectMapper objectMapper;

    public McpController(
            JdbcTemplate jdbcTemplate,
            ImportService importService,
            TaskService taskService,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.importService = importService;
        this.taskService = taskService;
        this.objectMapper = objectMapper;
    }

    @PostMapping
    public Map<String, Object> handle(@RequestBody Map<String, Object> req) {
        Object id = req.get("id");
        Object methodObj = req.get("method");
        String method = methodObj == null ? "" : String.valueOf(methodObj);

        if ("notifications/initialized".equals(method)) {
            return Map.of();
        }
        if ("initialize".equals(method)) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("protocolVersion", PROTOCOL_VERSION);
            result.put("capabilities", Map.of("tools", Map.of()));
            result.put("serverInfo", Map.of("name", "worknexus", "version", "0.1.0"));
            return success(id, result);
        }
        if ("tools/list".equals(method)) {
            return success(id, Map.of("tools", toolDefinitions()));
        }
        if ("tools/call".equals(method)) {
            return success(id, callTool(req));
        }
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", -32601);
        error.put("message", "Method not found: " + method);
        return error(id, error);
    }

    private Map<String, Object> success(Object id, Object result) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        resp.put("result", result);
        return resp;
    }

    private Map<String, Object> error(Object id, Map<String, Object> error) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        resp.put("error", error);
        return resp;
    }

    private Map<String, Object> callTool(Map<String, Object> req) {
        Map<String, Object> params = asMap(req.get("params"));
        Object nameObj = params.get("name");
        String name = nameObj == null ? null : String.valueOf(nameObj);
        Object rawArguments = params.get("arguments");
        Map<String, Object> arguments =
                rawArguments == null ? new LinkedHashMap<>() : asMap(rawArguments);

        if (name == null
                || !List.of("submit_import", "query_documents", "create_task_draft").contains(name)) {
            throw new IllegalArgumentException("Unknown tool: " + name);
        }

        String text;
        boolean isError = false;
        try {
            text = switch (name) {
                case "submit_import" -> submitImport(arguments);
                case "query_documents" -> queryDocuments(arguments);
                default -> createTaskDraft(arguments);
            };
        } catch (Exception ex) {
            isError = true;
            text = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        }

        Map<String, Object> contentItem = new LinkedHashMap<>();
        contentItem.put("type", "text");
        contentItem.put("text", text);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(contentItem));
        result.put("isError", isError);
        return result;
    }

    private String submitImport(Map<String, Object> args) {
        Long workspaceId = asLong(args.get("workspaceId"));
        Long operatorId = asLong(args.get("operatorId"));
        String fileName = asString(args.get("fileName"));
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("fileName is required");
        }
        String mime = asString(args.get("mime"));
        Long sizeBytes = asLong(args.get("sizeBytes"));
        String sourceType = stringOrDefault(args.get("sourceType"), SourceType.UPLOAD_DOC.name());
        String importMode = stringOrDefault(args.get("importMode"), PipelineCode.FULL_PIPELINE.name());
        String payloadJson = stringOrDefault(args.get("payloadJson"), "{}");
        String traceId = asString(args.get("traceId"));
        if (traceId == null || traceId.isBlank()) {
            traceId = TraceContext.current();
        }

        ImportRequest request = new ImportRequest(
                workspaceId,
                operatorId,
                fileName,
                mime,
                sizeBytes,
                SourceType.valueOf(sourceType),
                PipelineCode.valueOf(importMode),
                payloadJson,
                traceId);
        ImportResult result = importService.importDocument(request);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("documentId", result.getDocumentId());
        out.put("dataRecordId", result.getDataRecordId());
        out.put("traceId", traceId);
        return objectMapper.writeValueAsString(out);
    }

    @SuppressWarnings("unchecked")
    private String queryDocuments(Map<String, Object> args) {
        String keyword = asString(args.get("keyword"));
        String effectiveKeyword = keyword == null ? "" : keyword;

        int limit = DEFAULT_QUERY_LIMIT;
        Object limitObj = args.get("limit");
        if (limitObj != null) {
            limit = ((Number) limitObj).intValue();
        }
        if (limit > MAX_QUERY_LIMIT) {
            limit = MAX_QUERY_LIMIT;
        }

        String sql;
        List<Object> params = new ArrayList<>();
        if (effectiveKeyword.isBlank()) {
            sql = "SELECT id, title, doc_type, status, workspace_id, created_at "
                    + "FROM document ORDER BY id DESC LIMIT ?";
        } else {
            sql = "SELECT id, title, doc_type, status, workspace_id, created_at "
                    + "FROM document WHERE title LIKE CONCAT('%',?,'%') ORDER BY id DESC LIMIT ?";
            params.add(effectiveKeyword);
        }
        params.add(limit);

        List<Map<String, Object>> rows = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getObject("id", Long.class));
                    row.put("title", rs.getString("title"));
                    row.put("doc_type", rs.getString("doc_type"));
                    row.put("status", rs.getString("status"));
                    row.put("workspace_id", rs.getObject("workspace_id", Long.class));
                    row.put("created_at", rs.getObject("created_at", LocalDateTime.class));
                    return row;
                },
                params.toArray());
        return objectMapper.writeValueAsString(rows);
    }

    private String createTaskDraft(Map<String, Object> args) {
        String name = asString(args.get("name"));
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
        String itemsJson = asString(args.get("itemsJson"));
        if (itemsJson == null || itemsJson.isBlank()) {
            throw new IllegalArgumentException("itemsJson is required");
        }
        Long deptId = asLong(args.get("deptId"));
        Long createdBy = asLong(args.get("createdBy"));

        Long templateId = taskService.createTemplate(name, itemsJson, deptId, createdBy);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("templateId", templateId);
        return objectMapper.writeValueAsString(out);
    }

    private List<Map<String, Object>> toolDefinitions() {
        List<Map<String, Object>> tools = new ArrayList<>();

        Map<String, Object> submitProps = new LinkedHashMap<>();
        submitProps.put("workspaceId", Map.of("type", "integer", "description", "工作空间 ID"));
        submitProps.put("operatorId", Map.of("type", "integer", "description", "操作人 ID"));
        submitProps.put("fileName", Map.of("type", "string", "description", "文件名"));
        submitProps.put("mime", Map.of("type", "string", "description", "MIME 类型"));
        submitProps.put("sizeBytes", Map.of("type", "integer", "description", "文件大小（字节）"));
        submitProps.put("sourceType", Map.of(
                "type", "string",
                "enum", List.of("UPLOAD_DOC", "IMPORT_STRUCT", "DISTRIBUTED_COPY"),
                "default", "UPLOAD_DOC",
                "description", "来源类型"));
        submitProps.put("importMode", Map.of(
                "type", "string",
                "enum", List.of("FULL_PIPELINE", "CLASSIFY_ONLY"),
                "default", "FULL_PIPELINE",
                "description", "导入处理模式"));
        submitProps.put("payloadJson", Map.of(
                "type", "string", "default", "{}", "description", "结构化载荷 JSON 字符串"));
        submitProps.put("traceId", Map.of("type", "string", "description", "链路追踪 ID"));
        tools.add(tool(
                "submit_import",
                "提交文档或结构化数据导入，返回 documentId、dataRecordId 与 traceId",
                submitProps,
                List.of("workspaceId", "operatorId", "fileName")));

        Map<String, Object> queryProps = new LinkedHashMap<>();
        queryProps.put("keyword", Map.of("type", "string", "description", "标题关键字，可空"));
        queryProps.put("limit", Map.of(
                "type", "integer", "default", DEFAULT_QUERY_LIMIT,
                "maximum", MAX_QUERY_LIMIT, "description", "返回条数上限（默认 10，最大 50）"));
        tools.add(tool(
                "query_documents",
                "按标题关键字查询文档列表，按 id 倒序返回",
                queryProps,
                List.of()));

        Map<String, Object> draftProps = new LinkedHashMap<>();
        draftProps.put("name", Map.of("type", "string", "description", "任务书模板名称"));
        draftProps.put("itemsJson", Map.of("type", "string", "description", "任务项 JSON 数组字符串"));
        draftProps.put("deptId", Map.of("type", "integer", "description", "部门 ID，可空"));
        draftProps.put("createdBy", Map.of("type", "integer", "description", "创建人 ID，可空"));
        tools.add(tool(
                "create_task_draft",
                "创建任务书模板草稿，返回 templateId",
                draftProps,
                List.of("name", "itemsJson")));

        return tools;
    }

    private Map<String, Object> tool(
            String name,
            String description,
            Map<String, Object> properties,
            List<String> required) {
        Map<String, Object> inputSchema = new LinkedHashMap<>();
        inputSchema.put("type", "object");
        inputSchema.put("properties", properties);
        inputSchema.put("required", required);
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", description);
        tool.put("inputSchema", inputSchema);
        return tool;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return new LinkedHashMap<>();
    }

    private static Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        return ((Number) value).longValue();
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String stringOrDefault(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String s = String.valueOf(value);
        return s.isBlank() ? fallback : s;
    }
}
