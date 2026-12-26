package com.worknexus.api.common;

import com.worknexus.api.auth.CurrentUser;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * 登录与写接口的内存令牌桶限流过滤器（超限返回 429）。
 *
 * <p>顺序位于 AuthFilter 之后、ResponseCacheFilter 之前，以便优先使用已认证用户标识做限流键。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class RateLimitFilter extends OncePerRequestFilter {

    static final String REJECTED_METRIC = "worknexus.ratelimit.rejected";
    private static final String LOGIN_PATH = "/api/auth/login";
    private static final String CONSOLE_PREFIX = "/api/assistant/";
    private static final String FILE_UPLOAD_PATH = "/api/files/upload";
    private static final long STALE_BUCKET_MS = 5 * 60 * 1000L;
    private static final int BUCKET_MAP_LIMIT = 2000;

    private final GatewayProperties properties;
    private final MeterRegistry meterRegistry;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public RateLimitFilter(GatewayProperties properties, MeterRegistry meterRegistry) {
        this.properties = properties;
        this.meterRegistry = meterRegistry;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!properties.isRateLimitEnabled() || !"POST".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = request.getRequestURI();
        String category;
        int capacity;
        if (LOGIN_PATH.equals(path)) {
            category = "login";
            capacity = properties.getLoginPerMinute();
        } else if (path != null
                && (path.startsWith(CONSOLE_PREFIX) || FILE_UPLOAD_PATH.equals(path))) {
            category = "default";
            capacity = properties.getDefaultPerMinute();
        } else {
            filterChain.doFilter(request, response);
            return;
        }

        String key = resolveKey(request);
        long now = System.currentTimeMillis();
        if (buckets.size() > BUCKET_MAP_LIMIT) {
            cleanupStaleBuckets(key, now);
        }
        Bucket bucket = buckets.compute(key, (k, existing) -> {
            if (existing == null) {
                return new Bucket(capacity);
            }
            existing.resize(capacity);
            return existing;
        });

        if (bucket.tryAcquire(now)) {
            filterChain.doFilter(request, response);
            return;
        }

        long retryAfterSeconds = bucket.retryAfterSeconds(now);
        meterRegistry.counter(REJECTED_METRIC, "path", category).increment();
        reject(response, retryAfterSeconds);
    }

    private static String resolveKey(HttpServletRequest request) {
        Long userId = CurrentUser.get();
        if (userId != null) {
            return "user:" + userId;
        }
        String forwardedFor = request.getHeader("X-Forwarded-For");
        String ip = null;
        if (forwardedFor != null) {
            int comma = forwardedFor.indexOf(',');
            ip = (comma >= 0 ? forwardedFor.substring(0, comma) : forwardedFor).trim();
            if (ip.isEmpty()) {
                ip = null;
            }
        }
        if (ip == null) {
            ip = request.getRemoteAddr();
        }
        return "ip:" + ip;
    }

    private void cleanupStaleBuckets(String currentKey, long now) {
        buckets.entrySet().removeIf(entry ->
                !entry.getKey().equals(currentKey)
                        && now - entry.getValue().getLastUsedAt() > STALE_BUCKET_MS);
    }

    private void reject(HttpServletResponse response, long retryAfterSeconds) throws IOException {
        response.setStatus(429);
        response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", "42901");
        body.put("message", "操作过于频繁，请稍后再试");
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }

    /**
     * 内存令牌桶：容量为每分钟额度，初始满桶，按 capacity/60 每秒补充。
     */
    static final class Bucket {

        private int capacity;
        private double tokens;
        private long lastRefillAt;
        private volatile long lastUsedAt;

        Bucket(int capacity) {
            this.capacity = Math.max(capacity, 0);
            this.tokens = this.capacity;
            this.lastRefillAt = System.currentTimeMillis();
            this.lastUsedAt = this.lastRefillAt;
        }

        synchronized void resize(int newCapacity) {
            int safeCapacity = Math.max(newCapacity, 0);
            if (safeCapacity != capacity) {
                refill(System.currentTimeMillis());
                capacity = safeCapacity;
                if (tokens > capacity) {
                    tokens = capacity;
                }
            }
        }

        synchronized boolean tryAcquire(long now) {
            lastUsedAt = now;
            refill(now);
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            return false;
        }

        synchronized long retryAfterSeconds(long now) {
            lastUsedAt = now;
            refill(now);
            if (capacity <= 0) {
                return 60L;
            }
            double missing = Math.max(0.0, 1.0 - tokens);
            double seconds = missing / (capacity / 60.0);
            return Math.max(1L, (long) Math.ceil(seconds));
        }

        long getLastUsedAt() {
            return lastUsedAt;
        }

        private void refill(long now) {
            if (now > lastRefillAt) {
                double elapsedMs = now - lastRefillAt;
                tokens = Math.min(capacity, tokens + elapsedMs * capacity / 60000.0);
                lastRefillAt = now;
            }
        }
    }
}
