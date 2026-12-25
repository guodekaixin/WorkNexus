package com.worknexus.api.auth;

import com.worknexus.api.common.PhoneCipher;
import com.worknexus.common.TraceContext;
import com.worknexus.infra.rbac.CeoInitializer;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 首次访问 bootstrap：查询初始化状态，并在事务内创建唯一的顶级账户。
 */
@Service
public class BootstrapService {

    private static final String USER_ACTIVE = "ACTIVE";
    private static final int USERNAME_MIN_LENGTH = 3;
    private static final int USERNAME_MAX_LENGTH = 64;
    private static final int PASSWORD_MIN_LENGTH = 8;
    private static final int PASSWORD_MAX_LENGTH = 128;
    private static final int REAL_NAME_MAX_LENGTH = 64;
    private static final String DEFAULT_REAL_NAME = "顶级账户";

    private final JdbcTemplate jdbcTemplate;
    private final CeoInitializer ceoInitializer;
    private final PhoneCipher phoneCipher;

    public BootstrapService(
            JdbcTemplate jdbcTemplate, CeoInitializer ceoInitializer, PhoneCipher phoneCipher) {
        this.jdbcTemplate = jdbcTemplate;
        this.ceoInitializer = ceoInitializer;
        this.phoneCipher = phoneCipher;
    }

    /**
     * 查询 bootstrap 状态：initialized 以存在 is_top_admin=1 的 ACTIVE 用户为准。
     */
    public BootstrapState state() {
        boolean initialized = existsTopAdmin(USER_ACTIVE);
        boolean topAdminExists = existsTopAdmin(null);
        return new BootstrapState(initialized, topAdminExists);
    }

    /**
     * 创建唯一顶级账户：角色/部门/用户/角色绑定/审计在同一事务内完成。
     */
    @Transactional
    public CreatedTopAdmin createTopAdmin(BootstrapRequest request) {
        String username = validateUsername(request == null ? null : request.username());
        String password = validatePassword(request == null ? null : request.password());
        String realName = normalizeRealName(request == null ? null : request.realName());
        String phone = request == null ? null : request.phone();
        String phoneMasked = PhoneCipher.mask(phone);
        byte[] phoneEncrypted = phoneCipher.encrypt(phone);

        if (existsTopAdmin(null)) {
            throw topAdminExists();
        }

        Long roleId = ceoInitializer.ensureCeoRole();
        Long deptId = ceoInitializer.ensureRootDept();
        Long userId;
        try {
            userId = insertTopAdminUser(
                    username, realName, deptId, PasswordHasher.hash(password), phoneMasked, phoneEncrypted);
        } catch (DuplicateKeyException ex) {
            if (existsTopAdmin(null)) {
                throw topAdminExists();
            }
            throw new IllegalArgumentException("username already exists");
        }
        jdbcTemplate.update(
                "INSERT IGNORE INTO user_role (user_id, role_id) VALUES (?, ?)", userId, roleId);
        jdbcTemplate.update(
                "INSERT INTO audit_log (operator_id, action, target_type, target_id, "
                        + "data_scope, purpose, trace_id, created_at) "
                        + "VALUES (?, 'TOP_ADMIN_CREATED', 'USER', ?, 'ALL', ?, ?, NOW())",
                userId, userId, "首次访问创建顶级账户", TraceContext.current());
        return new CreatedTopAdmin(userId, username, List.of(CeoInitializer.CEO_ROLE_CODE));
    }

    private boolean existsTopAdmin(String status) {
        Integer count;
        if (status == null) {
            count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM `user` WHERE is_top_admin = 1", Integer.class);
        } else {
            count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM `user` WHERE is_top_admin = 1 AND status = ?",
                    Integer.class, status);
        }
        return count != null && count > 0;
    }

    private Long insertTopAdminUser(
            String username, String realName, Long deptId, String passwordHash,
            String phoneMasked, byte[] phoneEncrypted) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO `user` (username, real_name, dept_id, status, password_hash, "
                            + "phone, phone_cipher, is_top_admin, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, 1, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, username);
            ps.setString(2, realName);
            ps.setLong(3, deptId);
            ps.setString(4, USER_ACTIVE);
            ps.setString(5, passwordHash);
            ps.setString(6, phoneMasked);
            ps.setBytes(7, phoneEncrypted);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert did not return a generated key");
        }
        return key.longValue();
    }

    private static String validateUsername(String username) {
        if (username == null) {
            throw new IllegalArgumentException("用户名不能为空");
        }
        String trimmed = username.trim();
        if (trimmed.length() < USERNAME_MIN_LENGTH || trimmed.length() > USERNAME_MAX_LENGTH) {
            throw new IllegalArgumentException("用户名长度需为 3-64 个字符");
        }
        return trimmed;
    }

    private static String validatePassword(String password) {
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("口令不能为空");
        }
        if (password.length() < PASSWORD_MIN_LENGTH || password.length() > PASSWORD_MAX_LENGTH) {
            throw new IllegalArgumentException("口令长度需为 8-128 个字符");
        }
        return password;
    }

    private static String normalizeRealName(String realName) {
        if (realName == null || realName.isBlank()) {
            return DEFAULT_REAL_NAME;
        }
        String trimmed = realName.trim();
        if (trimmed.length() > REAL_NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("realName 长度不能超过 64 个字符");
        }
        return trimmed;
    }

    private static AuthException topAdminExists() {
        return new AuthException(409, "40901", "顶级账户已存在");
    }

    public record BootstrapState(boolean initialized, boolean topAdminExists) {
    }

    public record CreatedTopAdmin(Long userId, String username, List<String> roles) {
    }
}
