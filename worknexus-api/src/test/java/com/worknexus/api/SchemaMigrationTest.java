package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
class SchemaMigrationTest {

    private static final int EXPECTED_TABLE_COUNT = 47;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldCreateAll47TablesViaFlyway() {
        Integer tableCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name <> 'flyway_schema_history'",
                Integer.class);
        System.out.println("Schema table count (excluding flyway_schema_history) = " + tableCount);
        assertEquals(EXPECTED_TABLE_COUNT, tableCount);

        List<String> requiredTables =
                List.of("user", "document", "data_record", "document_distribution", "document_acl");
        for (String tableName : requiredTables) {
            Integer exists = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.tables "
                            + "WHERE table_schema = DATABASE() AND table_name = ?",
                    Integer.class, tableName);
            assertTrue(exists != null && exists == 1, "Expected table to exist: " + tableName);
        }
    }
}
