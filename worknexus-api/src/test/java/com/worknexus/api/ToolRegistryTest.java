package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.pipeline.agent.ToolExecution;
import com.worknexus.pipeline.agent.ToolRegistry;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ToolRegistryTest {

    private static final List<String> EXPECTED_TOOLS = List.of(
            "parse_strategy", "ocr_region", "segment_document", "assemble_structure",
            "validate_lossless", "refetch_or_reparse", "search_similar_docs",
            "query_category_tree", "query_db_snapshot", "apply_patch",
            "lookup_user_or_dept", "propose_archive", "notify_owner",
            "escalate_to_human", "create_task_draft");

    private ToolRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new ToolRegistry();
        registry.init();
    }

    @Test
    void shouldRegisterFifteenToolsQueryableByName() {
        assertEquals(15, registry.size());
        assertEquals(new HashSet<>(EXPECTED_TOOLS), new HashSet<>(registry.names()));
        for (String name : EXPECTED_TOOLS) {
            assertNotNull(registry.get(name), "missing tool: " + name);
            assertEquals(name, registry.get(name).name());
            assertNotNull(registry.get(name).description());
            assertFalse(registry.get(name).description().isBlank());
        }
    }

    @Test
    void shouldRejectUnregisteredTool() {
        assertThrows(IllegalArgumentException.class,
                () -> registry.newSession().execute("drop_table", "{}"));
    }

    @Test
    void shouldMarkSecondSameToolSameArgsCallAsDuplicate() {
        var session = registry.newSession();
        ToolExecution first = session.execute("parse_strategy", "{\"step\":0}");
        ToolExecution second = session.execute("parse_strategy", "{\"step\":0}");

        assertFalse(first.duplicate());
        assertTrue(second.duplicate());
        assertEquals(first.result(), second.result());
        assertEquals("parse_strategy", second.toolName());
    }
}
