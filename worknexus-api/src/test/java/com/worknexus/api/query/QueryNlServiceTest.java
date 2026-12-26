package com.worknexus.api.query;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.worknexus.pipeline.agent.ModelGateway.Filter;
import com.worknexus.pipeline.agent.ModelGateway.QueryDsl;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueryNlServiceTest {

    @Test
    void validDslDoesNotThrow() {
        QueryDsl dsl = new QueryDsl(
                "DOCUMENT",
                "SUM",
                "amount",
                List.of(
                        new Filter("doc_type", "eq", "报销单"),
                        new Filter("created_at", "gte", "2026-12-01"),
                        new Filter("created_at", "lte", "2026-12-31")),
                List.of("doc_type"));
        assertDoesNotThrow(() -> QueryNlService.validate(dsl));
        QueryDsl taskDsl = new QueryDsl(
                "TASK",
                "COUNT",
                null,
                List.of(new Filter("status", "eq", "TODO")),
                List.of("assignee_id"));
        assertDoesNotThrow(() -> QueryNlService.validate(taskDsl));
    }

    @Test
    void unknownEntityIsRejected() {
        assertInvalid(new QueryDsl("USER", "COUNT", null, List.of(), List.of()));
    }

    @Test
    void unknownMetricIsRejected() {
        assertInvalid(new QueryDsl("DOCUMENT", "AVG", null, List.of(), List.of()));
    }

    @Test
    void sumOnTaskIsRejected() {
        assertInvalid(new QueryDsl("TASK", "SUM", "amount", List.of(), List.of()));
    }

    @Test
    void sumWithWrongFieldIsRejected() {
        assertInvalid(new QueryDsl("DOCUMENT", "SUM", "title", List.of(), List.of()));
        assertInvalid(new QueryDsl("DOCUMENT", "SUM", null, List.of(), List.of()));
    }

    @Test
    void unknownFilterFieldIsRejected() {
        assertInvalid(new QueryDsl(
                "DOCUMENT", "COUNT", null,
                List.of(new Filter("title", "eq", "x")), List.of()));
    }

    @Test
    void unknownFilterOpIsRejected() {
        assertInvalid(new QueryDsl(
                "DOCUMENT", "COUNT", null,
                List.of(new Filter("doc_type", "like", "报销单")), List.of()));
    }

    @Test
    void blankFilterValueIsRejected() {
        assertInvalid(new QueryDsl(
                "DOCUMENT", "COUNT", null,
                List.of(new Filter("doc_type", "eq", "  ")), List.of()));
    }

    @Test
    void tooManyFiltersAreRejected() {
        List<Filter> filters = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            filters.add(new Filter("doc_type", "eq", "报销单"));
        }
        assertInvalid(new QueryDsl("DOCUMENT", "COUNT", null, filters, List.of()));
    }

    @Test
    void unknownGroupByIsRejected() {
        assertInvalid(new QueryDsl(
                "DOCUMENT", "COUNT", null, List.of(), List.of("created_at")));
    }

    @Test
    void documentGroupByStatusIsRejected() {
        assertInvalid(new QueryDsl(
                "DOCUMENT", "COUNT", null, List.of(), List.of("status")));
    }

    @Test
    void taskGroupByDocTypeIsRejected() {
        assertInvalid(new QueryDsl(
                "TASK", "COUNT", null, List.of(), List.of("doc_type")));
    }

    private static void assertInvalid(QueryDsl dsl) {
        assertThrows(IllegalArgumentException.class, () -> QueryNlService.validate(dsl));
    }
}
