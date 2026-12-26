package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.worknexus.pipeline.agent.ModelGateway;
import com.worknexus.pipeline.agent.StubModelGateway;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class TaskDraftIntegrationTest {

    private static final String DRAFT_URL = "/api/tasks/task-books/draft-items";

    @Autowired
    private MockMvc mockMvc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldSplitNumberedTextWithDueHints() throws Exception {
        String text = "1. 3月15日前提交报销单\n2、本周五完成周报\n- 整理归档材料";
        MvcResult result = mockMvc.perform(post(DRAFT_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("text", text))))
                .andReturn();
        assertEquals(200, result.getResponse().getStatus());

        Map<String, Object> body = json(result);
        List<Map<String, Object>> items = asList(body.get("items"));
        assertEquals(3, items.size());

        Map<String, Object> first = items.get(0);
        assertNotNull(first.get("title"));
        assertFalse(String.valueOf(first.get("title")).isBlank());
        assertNotNull(first.get("description"));
        assertFalse(String.valueOf(first.get("description")).isBlank());
        assertEquals("3月15日", first.get("dueHint"));
        assertEquals("本周五", items.get(1).get("dueHint"));
        assertNull(items.get(2).get("dueHint"));
        assertEquals("3月15日前提交报销单", first.get("description"));
        assertEquals("3月15日前提交报销单", first.get("title"));
    }

    @Test
    void shouldRejectBlankText() throws Exception {
        MvcResult result = mockMvc.perform(post(DRAFT_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"   \"}"))
                .andReturn();
        assertEquals(400, result.getResponse().getStatus());
        assertEquals("40001", json(result).get("code"));
    }

    @Test
    void shouldRejectTooLongText() throws Exception {
        String text = "字".repeat(2001);
        MvcResult result = mockMvc.perform(post(DRAFT_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("text", text))))
                .andReturn();
        assertEquals(400, result.getResponse().getStatus());
        assertEquals("40001", json(result).get("code"));
    }

    @Test
    void shouldRejectMissingText() throws Exception {
        MvcResult result = mockMvc.perform(post(DRAFT_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andReturn();
        assertEquals(400, result.getResponse().getStatus());
        assertEquals("40001", json(result).get("code"));
    }

    @Test
    void stubShouldStripBulletsAndTruncateTitleToFortyChars() {
        StubModelGateway stub = new StubModelGateway(null);
        String longText = "ABCDEFGHIJKLMNOPQRSTUVWXYZABCDEFGHIJKLMNOPQRSTUVWXYZ";
        List<ModelGateway.TaskItemDraft> items = stub.extractTaskItems(
                longText + "\n（1）今天交材料；2) 下周五前复核; 3. 本月底盘点; 4. 后天例会");

        assertEquals(5, items.size());
        assertEquals(40, items.get(0).title().length());
        assertEquals(longText, items.get(0).description());
        assertNull(items.get(0).dueHint());
        assertEquals("今天交材料", items.get(1).title());
        assertEquals("今天", items.get(1).dueHint());
        assertEquals("下周五前复核", items.get(2).title());
        assertEquals("下周五", items.get(2).dueHint());
        assertEquals("本月底盘点", items.get(3).description());
        assertEquals("本月底", items.get(3).dueHint());
        assertEquals("后天", items.get(4).dueHint());
    }

    @Test
    void stubShouldCapAtFiftyAndRejectEmptyInput() {
        StubModelGateway stub = new StubModelGateway(null);
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            builder.append(i + 1).append(". 事项").append(i + 1).append('\n');
        }
        List<ModelGateway.TaskItemDraft> items = stub.extractTaskItems(builder.toString());
        assertEquals(50, items.size());
        assertEquals("事项1", items.get(0).title());
        assertEquals("事项50", items.get(49).title());

        assertThrows(IllegalArgumentException.class, () -> stub.extractTaskItems(" \n ；; \n- "));
        assertThrows(IllegalArgumentException.class, () -> stub.extractTaskItems(null));
        assertTrue(items.stream().allMatch(item -> item.title() != null));
    }

    private Map<String, Object> json(MvcResult result) throws Exception {
        return objectMapper.readValue(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8), Map.class);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asList(Object value) {
        return (List<Map<String, Object>>) value;
    }
}
