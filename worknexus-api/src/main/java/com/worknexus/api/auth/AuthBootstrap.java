package com.worknexus.api.auth;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 开发环境引导：bootstrap-password 非空时，为 password_hash IS NULL 的 ACTIVE 用户写入该口令的哈希。
 */
@Component
public class AuthBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AuthBootstrap.class);

    private final AuthProperties properties;
    private final JdbcTemplate jdbcTemplate;

    public AuthBootstrap(AuthProperties properties, JdbcTemplate jdbcTemplate) {
        this.properties = properties;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        String bootstrapPassword = properties.getBootstrapPassword();
        if (bootstrapPassword == null || bootstrapPassword.isEmpty()) {
            return;
        }
        List<Long> userIds = jdbcTemplate.queryForList(
                "SELECT id FROM `user` WHERE status = 'ACTIVE' AND password_hash IS NULL",
                Long.class);
        int updated = 0;
        for (Long userId : userIds) {
            String hash = PasswordHasher.hash(bootstrapPassword);
            updated += jdbcTemplate.update(
                    "UPDATE `user` SET password_hash = ? "
                            + "WHERE id = ? AND status = 'ACTIVE' AND password_hash IS NULL",
                    hash,
                    userId);
        }
        if (updated > 0) {
            log.warn("worknexus.auth.bootstrap-password is set: initialized password_hash "
                    + "for {} active user(s) with NULL hash (dev convenience only)", updated);
        }
    }
}
