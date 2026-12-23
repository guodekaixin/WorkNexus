package com.worknexus.api.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 登录鉴权配置（worknexus.auth.*）。
 */
@Component
public class AuthProperties {

    private final boolean enabled;
    private final String secret;
    private final long tokenTtlMs;
    private final String bootstrapPassword;

    public AuthProperties(
            @Value("${worknexus.auth.enabled:false}") boolean enabled,
            @Value("${worknexus.auth.secret:}") String secret,
            @Value("${worknexus.auth.token-ttl-ms:7200000}") long tokenTtlMs,
            @Value("${worknexus.auth.bootstrap-password:}") String bootstrapPassword) {
        this.enabled = enabled;
        this.secret = secret;
        this.tokenTtlMs = tokenTtlMs;
        this.bootstrapPassword = bootstrapPassword;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getSecret() {
        return secret;
    }

    public long getTokenTtlMs() {
        return tokenTtlMs;
    }

    public String getBootstrapPassword() {
        return bootstrapPassword;
    }
}
