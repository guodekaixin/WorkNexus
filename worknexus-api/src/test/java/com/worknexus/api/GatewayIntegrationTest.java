package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.common.TraceContext;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
        "worknexus.gateway.rate-limit.enabled=true",
        "worknexus.gateway.rate-limit.login-per-minute=2",
        "worknexus.gateway.cache.enabled=true",
        "worknexus.gateway.cache.ttl-ms=60000"
})
@AutoConfigureMockMvc
class GatewayIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicInteger traceSequence = new AtomicInteger();

    private String tracePrefix;

    @BeforeEach
    void setUp() {
        CurrentUser.clear();
        TraceContext.clear();
        tracePrefix = "gw-it-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.update(
                "DELETE FROM audit_log WHERE trace_id LIKE ?", tracePrefix + "%");
        CurrentUser.clear();
        TraceContext.clear();
    }

    @Test
    void efficiencyResponseIsCachedOnSecondGet() throws Exception {
        MvcResult first = mockMvc.perform(get("/api/metrics/efficiency")
                        .header("X-Trace-Id", nextTraceId()))
                .andReturn();
        assertEquals(200, first.getResponse().getStatus());
        assertEquals("MISS", first.getResponse().getHeader("X-Cache"));

        MvcResult second = mockMvc.perform(get("/api/metrics/efficiency")
                        .header("X-Trace-Id", nextTraceId()))
                .andReturn();
        assertEquals(200, second.getResponse().getStatus());
        assertEquals("HIT", second.getResponse().getHeader("X-Cache"));
        assertEquals(
                first.getResponse().getContentAsString(StandardCharsets.UTF_8),
                second.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void loginIsRateLimitedAfterConfiguredPerMinute() throws Exception {
        String username = "gw_missing_" + UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", username);
        payload.put("password", "not-a-real-password");
        String content = objectMapper.writeValueAsString(payload);

        for (int i = 0; i < 2; i++) {
            MvcResult result = mockMvc.perform(post("/api/auth/login")
                            .header("X-Forwarded-For", "10.9.9.9")
                            .header("X-Trace-Id", nextTraceId())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(content))
                    .andReturn();
            int status = result.getResponse().getStatus();
            assertTrue(status == 401 || status == 400,
                    "unexpected login status before rate limit: " + status);
        }

        MvcResult limited = mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "10.9.9.9")
                        .header("X-Trace-Id", nextTraceId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(content))
                .andReturn();
        assertEquals(429, limited.getResponse().getStatus());
        assertNotNull(limited.getResponse().getHeader("Retry-After"));
        Map<?, ?> body = objectMapper.readValue(
                limited.getResponse().getContentAsString(StandardCharsets.UTF_8), Map.class);
        assertEquals("42901", body.get("code"));
    }

    private String nextTraceId() {
        return tracePrefix + "-" + traceSequence.incrementAndGet();
    }
}
