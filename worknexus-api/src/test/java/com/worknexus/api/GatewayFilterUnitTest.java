package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.api.auth.CurrentUser;
import com.worknexus.api.common.GatewayProperties;
import com.worknexus.api.common.RateLimitFilter;
import com.worknexus.api.common.ResponseCacheFilter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

class GatewayFilterUnitTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
    }

    @Test
    void loginRateLimitRejectsThirdRequestFromSameIpAndAllowsOtherIp() throws Exception {
        GatewayProperties properties = new GatewayProperties(true, 5000, true, 2, 60);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RateLimitFilter filter = new RateLimitFilter(properties, registry);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest request = loginRequest("10.0.0.1");
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertNotNull(chain.getRequest());
            assertEquals(200, response.getStatus());
        }

        MockHttpServletRequest thirdRequest = loginRequest("10.0.0.1");
        MockHttpServletResponse thirdResponse = new MockHttpServletResponse();
        MockFilterChain thirdChain = new MockFilterChain();
        filter.doFilter(thirdRequest, thirdResponse, thirdChain);

        assertNull(thirdChain.getRequest());
        assertEquals(429, thirdResponse.getStatus());
        String retryAfter = thirdResponse.getHeader("Retry-After");
        assertNotNull(retryAfter);
        assertTrue(Long.parseLong(retryAfter) >= 1L);
        String body = thirdResponse.getContentAsString(StandardCharsets.UTF_8);
        Map<?, ?> json = objectMapper.readValue(body, Map.class);
        assertEquals("42901", json.get("code"));

        MockHttpServletRequest otherIpRequest = loginRequest("10.0.0.2");
        MockHttpServletResponse otherIpResponse = new MockHttpServletResponse();
        MockFilterChain otherIpChain = new MockFilterChain();
        filter.doFilter(otherIpRequest, otherIpResponse, otherIpChain);
        assertNotNull(otherIpChain.getRequest());

        Counter counter = registry.find("worknexus.ratelimit.rejected")
                .tag("path", "login")
                .counter();
        assertNotNull(counter);
        assertEquals(1.0, counter.count());
    }

    @Test
    void rateLimitDisabledLetsSameIpPassRepeatedly() throws Exception {
        GatewayProperties properties = new GatewayProperties(true, 5000, false, 2, 60);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RateLimitFilter filter = new RateLimitFilter(properties, registry);

        for (int i = 0; i < 5; i++) {
            MockHttpServletRequest request = loginRequest("10.0.0.1");
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertNotNull(chain.getRequest());
            assertEquals(200, response.getStatus());
        }
        assertNull(registry.find("worknexus.ratelimit.rejected").counter());
    }

    @Test
    void loginRateLimitAppliesToLoopbackRemoteAddrWithoutForwardedHeader() throws Exception {
        GatewayProperties properties = new GatewayProperties(true, 5000, true, 2, 60);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RateLimitFilter filter = new RateLimitFilter(properties, registry);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
            request.setRemoteAddr("127.0.0.1");
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertNotNull(chain.getRequest());
            assertEquals(200, response.getStatus());
        }

        MockHttpServletRequest thirdRequest = new MockHttpServletRequest("POST", "/api/auth/login");
        thirdRequest.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse thirdResponse = new MockHttpServletResponse();
        MockFilterChain thirdChain = new MockFilterChain();
        filter.doFilter(thirdRequest, thirdResponse, thirdChain);

        assertNull(thirdChain.getRequest());
        assertEquals(429, thirdResponse.getStatus());
        Map<?, ?> json = objectMapper.readValue(
                thirdResponse.getContentAsString(StandardCharsets.UTF_8), Map.class);
        assertEquals("42901", json.get("code"));
    }

    @Test
    void cacheHitsThenExpiresAfterTtl() throws Exception {
        GatewayProperties properties = new GatewayProperties(true, 500, true, 10, 60);
        ResponseCacheFilter filter = new ResponseCacheFilter(properties);
        AtomicInteger chainCalls = new AtomicInteger();
        CurrentUser.set(101L);

        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        filter.doFilter(cacheRequest(), firstResponse, jsonChain(chainCalls));
        assertEquals(1, chainCalls.get());
        assertEquals("MISS", firstResponse.getHeader("X-Cache"));
        String firstBody = firstResponse.getContentAsString(StandardCharsets.UTF_8);

        MockHttpServletResponse secondResponse = new MockHttpServletResponse();
        filter.doFilter(cacheRequest(), secondResponse, jsonChain(chainCalls));
        assertEquals(1, chainCalls.get());
        assertEquals("HIT", secondResponse.getHeader("X-Cache"));
        assertEquals(firstBody, secondResponse.getContentAsString(StandardCharsets.UTF_8));

        Thread.sleep(600);

        MockHttpServletResponse thirdResponse = new MockHttpServletResponse();
        filter.doFilter(cacheRequest(), thirdResponse, jsonChain(chainCalls));
        assertEquals(2, chainCalls.get());
        assertEquals("MISS", thirdResponse.getHeader("X-Cache"));
    }

    @Test
    void cacheIsNotSharedBetweenUsers() throws Exception {
        GatewayProperties properties = new GatewayProperties(true, 5000, true, 10, 60);
        ResponseCacheFilter filter = new ResponseCacheFilter(properties);
        AtomicInteger chainCalls = new AtomicInteger();

        CurrentUser.set(101L);
        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        filter.doFilter(cacheRequest(), firstResponse, jsonChain(chainCalls));
        assertEquals(1, chainCalls.get());
        assertEquals("MISS", firstResponse.getHeader("X-Cache"));

        CurrentUser.set(102L);
        MockHttpServletResponse secondResponse = new MockHttpServletResponse();
        filter.doFilter(cacheRequest(), secondResponse, jsonChain(chainCalls));
        assertEquals(2, chainCalls.get());
        assertEquals("MISS", secondResponse.getHeader("X-Cache"));

        CurrentUser.set(101L);
        MockHttpServletResponse thirdResponse = new MockHttpServletResponse();
        filter.doFilter(cacheRequest(), thirdResponse, jsonChain(chainCalls));
        assertEquals(2, chainCalls.get());
        assertEquals("HIT", thirdResponse.getHeader("X-Cache"));
    }

    private static MockHttpServletRequest loginRequest(String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setContentType("application/json");
        request.addHeader("X-Forwarded-For", forwardedFor);
        return request;
    }

    private static MockHttpServletRequest cacheRequest() {
        return new MockHttpServletRequest("GET", "/api/metrics/efficiency");
    }

    private static FilterChain jsonChain(AtomicInteger counter) {
        return (request, response) -> {
            counter.incrementAndGet();
            new MockFilterChain(new JsonServlet()).doFilter(request, response);
        };
    }

    private static final class JsonServlet extends HttpServlet {

        @Override
        protected void service(HttpServletRequest request, HttpServletResponse response)
                throws IOException {
            response.setContentType("application/json");
            response.getOutputStream().write(
                    "{\"ok\":true,\"items\":[1,2,3]}".getBytes(StandardCharsets.UTF_8));
        }
    }
}
