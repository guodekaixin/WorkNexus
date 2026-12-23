package com.worknexus.api.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 令牌签发与校验：payload(JSON: uid/username/exp) + HMAC-SHA256 签名，Base64URL 编码。
 */
@Component
public class TokenService {

    private static final Logger log = LoggerFactory.getLogger(TokenService.class);
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int RANDOM_KEY_BYTES = 32;

    private final AuthProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final byte[] signingKey;

    public TokenService(AuthProperties properties) {
        this.properties = properties;
        this.signingKey = resolveSigningKey(properties);
    }

    private static byte[] resolveSigningKey(AuthProperties properties) {
        String secret = properties.getSecret();
        if (secret != null && !secret.isBlank()) {
            return secret.getBytes(StandardCharsets.UTF_8);
        }
        byte[] generated = new byte[RANDOM_KEY_BYTES];
        new SecureRandom().nextBytes(generated);
        if (properties.isEnabled()) {
            log.warn("worknexus.auth.secret is empty while auth is enabled; "
                    + "using a randomly generated in-process signing key (tokens invalid after restart)");
        }
        return generated;
    }

    public IssuedToken issue(Long userId, String username) {
        long now = System.currentTimeMillis();
        long expiresAt = now + properties.getTokenTtlMs();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uid", userId);
        payload.put("username", username);
        payload.put("exp", expiresAt);
        String payloadPart = encode(objectMapper.writeValueAsBytes(payload));
        String signaturePart = encode(sign(payloadPart.getBytes(StandardCharsets.UTF_8)));
        return new IssuedToken(payloadPart + "." + signaturePart, expiresAt);
    }

    /**
     * 校验令牌签名与有效期；无效/过期/篡改返回 null。
     */
    public AuthToken verify(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot != token.lastIndexOf('.') || dot == token.length() - 1) {
            return null;
        }
        String payloadPart = token.substring(0, dot);
        String signaturePart = token.substring(dot + 1);
        byte[] providedSignature;
        try {
            providedSignature = Base64.getUrlDecoder().decode(signaturePart);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        byte[] expectedSignature = sign(payloadPart.getBytes(StandardCharsets.UTF_8));
        if (!MessageDigest.isEqual(expectedSignature, providedSignature)) {
            return null;
        }
        try {
            byte[] payloadBytes = Base64.getUrlDecoder().decode(payloadPart);
            Map<?, ?> payload = objectMapper.readValue(payloadBytes, Map.class);
            Object uidObj = payload.get("uid");
            Object usernameObj = payload.get("username");
            Object expObj = payload.get("exp");
            if (!(uidObj instanceof Number uidNumber)
                    || !(usernameObj instanceof String username)
                    || !(expObj instanceof Number expNumber)) {
                return null;
            }
            long expiresAt = expNumber.longValue();
            if (expiresAt <= System.currentTimeMillis()) {
                return null;
            }
            return new AuthToken(uidNumber.longValue(), username, expiresAt);
        } catch (Exception ex) {
            return null;
        }
    }

    private byte[] sign(byte[] data) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(signingKey, HMAC_ALGORITHM));
            return mac.doFinal(data);
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC signing failed", ex);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record IssuedToken(String token, long expiresAt) {
    }

    public record AuthToken(Long userId, String username, long expiresAt) {
    }
}
