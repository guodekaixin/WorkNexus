package com.worknexus.api.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 网关配置（worknexus.gateway.*）：只读接口响应缓存与登录/写接口限流。
 */
@Component
public class GatewayProperties {

    private final boolean cacheEnabled;
    private final long cacheTtlMs;
    private final boolean rateLimitEnabled;
    private final int loginPerMinute;
    private final int defaultPerMinute;

    public GatewayProperties(
            @Value("${worknexus.gateway.cache.enabled:true}") boolean cacheEnabled,
            @Value("${worknexus.gateway.cache.ttl-ms:5000}") long cacheTtlMs,
            @Value("${worknexus.gateway.rate-limit.enabled:true}") boolean rateLimitEnabled,
            @Value("${worknexus.gateway.rate-limit.login-per-minute:10}") int loginPerMinute,
            @Value("${worknexus.gateway.rate-limit.default-per-minute:60}") int defaultPerMinute) {
        this.cacheEnabled = cacheEnabled;
        this.cacheTtlMs = cacheTtlMs;
        this.rateLimitEnabled = rateLimitEnabled;
        this.loginPerMinute = loginPerMinute;
        this.defaultPerMinute = defaultPerMinute;
    }

    public boolean isCacheEnabled() {
        return cacheEnabled;
    }

    public long getCacheTtlMs() {
        return cacheTtlMs;
    }

    public boolean isRateLimitEnabled() {
        return rateLimitEnabled;
    }

    public int getLoginPerMinute() {
        return loginPerMinute;
    }

    public int getDefaultPerMinute() {
        return defaultPerMinute;
    }
}
