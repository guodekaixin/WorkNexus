package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.api.mcp.McpController;
import com.worknexus.common.TraceContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class McpIntegrationTest {

    @Autowired
    private McpController mcpController;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String templateName;
    private Long documentId;
    private Long dataRecordId;
    private Long fileAssetId;
    private String importTraceId;

    @BeforeEach
    void resetTracking() {
        templateName = null;
        documentId = null;
        dataRecordId = null;
        fileAssetId = null;
        importTraceId = null;
    }

    @AfterEach
    void cleanUpOwnRows() {
        if (templateName != null) {
            jdbcTemplate.update("DELETE FROM task_template WHERE name = ?", templateName);
        }
        if (dataRecordId != null) {
            jdbcTemplate.update("DELETE FROM data_record WHERE id = ?", dataRecordId);
        }
        if (documentId != null) {
            jdbcTemplate.update("DELETE FROM document WHERE id = ?", documentId);
        }
        if (fileAssetId != null) {
            jdbcTemplate.update("DELETE FROM file_asset WHERE id = ?", fileAssetId);
        }
        if (importTraceId != null) {
            jdbcTemplate.update("DELETE FROM import_operation WHERE trace_id = ?", importTraceId);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldHandleInitialize() {
        Map<String, Object> req = Map.of(
                "jsonrpc", "2.0", "id", 1, "method", "initialize");

        Map<String, Object> resp = mcpController.handle(req);

        assertEquals("2.0", resp.get("jsonrpc"));
        assertEquals(1, resp.get("id"));
        Map<String, Object> result = (Map<String, Object>) resp.get("result");
        assertNotNull(result);
        assertEquals("2024-11-05", result.get("protocolVersion"));
        Map<String, Object> serverInfo = (Map<String, Object>) result.get("serverInfo");
        assertNotNull(serverInfo);
        assertEquals("worknexus", serverInfo.get("name"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldListThreeTools() {
        Map<String, Object> req = Map.of(
                "jsonrpc", "2.0", "id", 2, "method", "tools/list");

        Map<String, Object> resp = mcpController.handle(req);

        Map<String, Object> result = (Map<String, Object>) resp.get("result");
        List<Map<String, Object>> tools = (List<Map<String, Object>>) result.get("tools");
        assertNotNull(tools);
        assertEquals(3, tools.size());
        Set<String> names = tools.stream()
                .map(t -> String.valueOf(t.get("name")))
                .collect(Collectors.toSet());
        assertTrue(names.containsAll(
                Set.of("submit_import", "query_documents", "create_task_draft")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldCreateTaskDraftViaToolsCall() {
        templateName = "mcp-test-" + UUID.randomUUID();
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("name", templateName);
        arguments.put("itemsJson", "[{\"title\":\"t1\"}]");

        Map<String, Object> result = callTool("create_task_draft", arguments);

        assertEquals(Boolean.FALSE, result.get("isError"));
        String text = extractText(result);
        Map<String, Object> parsed = objectMapper.readValue(text, Map.class);
        Object templateIdObj = parsed.get("templateId");
        assertNotNull(templateIdObj);
        Long templateId = ((Number) templateIdObj).longValue();

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_template WHERE id = ? AND name = ?",
                Integer.class, templateId, templateName);
        assertEquals(1, count);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSubmitImportViaToolsCall() {
        importTraceId = "mcp-test-" + UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("fileName", "mcp-test.docx");
        arguments.put("workspaceId", 100);
        arguments.put("operatorId", 200);
        arguments.put("sizeBytes", 10);
        arguments.put("payloadJson", "{\"k\":1}");

        TraceContext.set(importTraceId);
        Map<String, Object> result;
        try {
            result = callTool("submit_import", arguments);
        } finally {
            TraceContext.clear();
        }

        assertEquals(Boolean.FALSE, result.get("isError"));
        String text = extractText(result);
        assertTrue(text.contains("documentId"));
        Map<String, Object> parsed = objectMapper.readValue(text, Map.class);
        assertNotNull(parsed.get("documentId"));
        assertNotNull(parsed.get("dataRecordId"));
        documentId = ((Number) parsed.get("documentId")).longValue();
        dataRecordId = ((Number) parsed.get("dataRecordId")).longValue();
        assertEquals(importTraceId, parsed.get("traceId"));

        Integer documentCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM document WHERE id = ?", Integer.class, documentId);
        Integer dataRecordCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM data_record WHERE id = ?", Integer.class, dataRecordId);
        assertEquals(1, documentCount);
        assertEquals(1, dataRecordCount);
        fileAssetId = jdbcTemplate.queryForObject(
                "SELECT file_asset_id FROM document WHERE id = ?", Long.class, documentId);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldRejectSubmitImportWithoutFileName() {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("workspaceId", 100);
        arguments.put("operatorId", 200);
        arguments.put("sizeBytes", 10);

        Map<String, Object> result = callTool("submit_import", arguments);

        assertEquals(Boolean.TRUE, result.get("isError"));
        assertTrue(extractText(result).contains("fileName is required"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldQueryDocumentsByKeyword() {
        importTraceId = "mcp-test-" + UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> importArgs = new LinkedHashMap<>();
        importArgs.put("fileName", "mcp-test.docx");
        importArgs.put("workspaceId", 100);
        importArgs.put("operatorId", 200);
        importArgs.put("sizeBytes", 10);
        importArgs.put("payloadJson", "{\"k\":1}");
        TraceContext.set(importTraceId);
        Map<String, Object> importResult;
        try {
            importResult = callTool("submit_import", importArgs);
        } finally {
            TraceContext.clear();
        }
        assertEquals(Boolean.FALSE, importResult.get("isError"));
        Map<String, Object> importParsed =
                objectMapper.readValue(extractText(importResult), Map.class);
        documentId = ((Number) importParsed.get("documentId")).longValue();
        dataRecordId = ((Number) importParsed.get("dataRecordId")).longValue();
        fileAssetId = jdbcTemplate.queryForObject(
                "SELECT file_asset_id FROM document WHERE id = ?", Long.class, documentId);

        Map<String, Object> queryArgs = new LinkedHashMap<>();
        queryArgs.put("keyword", "mcp-test");
        Map<String, Object> queryResult = callTool("query_documents", queryArgs);

        assertEquals(Boolean.FALSE, queryResult.get("isError"));
        List<Map<String, Object>> rows = objectMapper.readValue(extractText(queryResult), List.class);
        assertFalse(rows.isEmpty());
        assertTrue(rows.stream().anyMatch(row ->
                row.get("id") != null
                        && ((Number) row.get("id")).longValue() == documentId));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldReturnMethodNotFoundForUnknownMethod() {
        Map<String, Object> req = Map.of(
                "jsonrpc", "2.0", "id", 9, "method", "foo/bar");

        Map<String, Object> resp = mcpController.handle(req);

        assertEquals("2.0", resp.get("jsonrpc"));
        assertEquals(9, resp.get("id"));
        Map<String, Object> error = (Map<String, Object>) resp.get("error");
        assertNotNull(error);
        assertEquals(-32601, ((Number) error.get("code")).intValue());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> callTool(String name, Map<String, Object> arguments) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", name);
        params.put("arguments", arguments);
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("jsonrpc", "2.0");
        req.put("id", 100);
        req.put("method", "tools/call");
        req.put("params", params);
        Map<String, Object> resp = mcpController.handle(req);
        assertNotNull(resp.get("result"));
        return (Map<String, Object>) resp.get("result");
    }

    @SuppressWarnings("unchecked")
    private String extractText(Map<String, Object> result) {
        List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        assertNotNull(content);
        assertFalse(content.isEmpty());
        return String.valueOf(content.get(0).get("text"));
    }
}
