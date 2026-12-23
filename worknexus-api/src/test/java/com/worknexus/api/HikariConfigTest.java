package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.InputStream;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * W9-3 默认连接池配置冒烟：校验 application.yml 中 spring.datasource.hikari 的默认值与环境变量占位。
 * 仅解析 classpath 下的 YAML，不启动 Spring 上下文、不连接数据库，离线可运行。
 */
class HikariConfigTest {

    @Test
    @SuppressWarnings("unchecked")
    void applicationYmlDeclaresEnvOverridableHikariDefaults() throws Exception {
        Map<String, Object> root;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("application.yml")) {
            assertNotNull(in, "application.yml should be on classpath");
            root = new Yaml().load(in);
        }
        assertNotNull(root, "application.yml should not be empty");

        Map<String, Object> spring = (Map<String, Object>) root.get("spring");
        assertNotNull(spring, "spring section missing");
        Map<String, Object> datasource = (Map<String, Object>) spring.get("datasource");
        assertNotNull(datasource, "spring.datasource section missing");
        Map<String, Object> hikari = (Map<String, Object>) datasource.get("hikari");
        assertNotNull(hikari, "spring.datasource.hikari section missing");

        assertEquals("${DB_POOL_MAX:30}", hikari.get("maximum-pool-size"));
        assertEquals("${DB_POOL_MIN_IDLE:10}", hikari.get("minimum-idle"));
        assertEquals("${DB_POOL_CONNECTION_TIMEOUT_MS:10000}", hikari.get("connection-timeout"));
        assertEquals("${DB_POOL_VALIDATION_TIMEOUT_MS:5000}", hikari.get("validation-timeout"));
        assertEquals("${DB_POOL_IDLE_TIMEOUT_MS:600000}", hikari.get("idle-timeout"));
        assertEquals("${DB_POOL_MAX_LIFETIME_MS:1800000}", hikari.get("max-lifetime"));
        assertEquals("${DB_POOL_LEAK_DETECTION_MS:0}", hikari.get("leak-detection-threshold"));
    }
}
