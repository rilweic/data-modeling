package com.datamodeling.iam.service;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final int PBKDF2_ITERATIONS = 65536;
    private static final int KEY_LENGTH_BITS = 256;

    private final JdbcTemplate jdbcTemplate;
    private final String bootstrapAdminPassword;
    private final SecureRandom secureRandom = new SecureRandom();

    public AuthService(
            JdbcTemplate jdbcTemplate,
            @Value("${datamodeling.bootstrap.admin-password:}") String bootstrapAdminPassword
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.bootstrapAdminPassword = bootstrapAdminPassword;
    }

    public record UserInfo(long id, long tenantId, String username, String displayName, String roleCode) {}
    public record LoginResult(String token, UserInfo user) {}

    /**
     * Initializes an admin user only if none exists.
     * Uses DM_INIT_ADMIN_PASSWORD if configured; otherwise generates a one-time random password.
     */
    @PostConstruct
    public void seedDefaultAdmin() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM iam_user WHERE tenant_id = 1 AND username = 'admin'", Integer.class);
        if (count == null || count == 0) {
            boolean generated = (bootstrapAdminPassword == null || bootstrapAdminPassword.isBlank());
            String initialPassword = generated ? generateRandomPassword() : bootstrapAdminPassword;
            String hash = hashPassword(initialPassword);
            jdbcTemplate.update("""
                    INSERT IGNORE INTO iam_user (tenant_id, username, display_name, password_hash, role_code, status)
                    VALUES (1, 'admin', '系统管理员', ?, 'TENANT_ADMIN', 'ACTIVE')
                    """, hash);
            if (generated) {
                log.warn("Initialized bootstrap 'admin' account with one-time generated password: {} (please change immediately)", initialPassword);
            } else {
                log.info("Initialized bootstrap 'admin' account using configured DM_INIT_ADMIN_PASSWORD");
            }
        }
    }

    private String generateRandomPassword() {
        byte[] bytes = new byte[12];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public LoginResult login(String username, String password) {
        List<UserRow> users = jdbcTemplate.query("""
                SELECT id, tenant_id, username, display_name, password_hash, role_code, status
                FROM iam_user WHERE tenant_id = 1 AND username = ?
                """, (rs, r) -> new UserRow(
                rs.getLong("id"), rs.getLong("tenant_id"), rs.getString("username"),
                rs.getString("display_name"), rs.getString("password_hash"),
                rs.getString("role_code"), rs.getString("status")
        ), username.trim());

        if (users.isEmpty() || !"ACTIVE".equals(users.get(0).status()) || !verifyPassword(password, users.get(0).passwordHash())) {
            throw new DomainException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }

        UserRow u = users.get(0);
        String token = generateToken();
        LocalDateTime expiresAt = LocalDateTime.now().plusDays(7);
        jdbcTemplate.update("""
                INSERT INTO iam_session (token, user_id, tenant_id, username, display_name, role_code, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, token, u.id(), u.tenantId(), u.username(), u.displayName(), u.roleCode(), Timestamp.valueOf(expiresAt));

        return new LoginResult(token, new UserInfo(u.id(), u.tenantId(), u.username(), u.displayName(), u.roleCode()));
    }

    public Optional<UserInfo> resolveToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        List<UserInfo> list = jdbcTemplate.query("""
                SELECT user_id, tenant_id, username, display_name, role_code
                FROM iam_session
                WHERE token = ? AND expires_at > CURRENT_TIMESTAMP(3)
                """, (rs, r) -> new UserInfo(
                rs.getLong("user_id"), rs.getLong("tenant_id"), rs.getString("username"),
                rs.getString("display_name"), rs.getString("role_code")
        ), token.trim());
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    public void logout(String token) {
        if (token != null && !token.isBlank()) {
            jdbcTemplate.update("DELETE FROM iam_session WHERE token = ?", token.trim());
        }
    }

    private String generateToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public String hashPassword(String rawPassword) {
        try {
            byte[] salt = new byte[16];
            secureRandom.nextBytes(salt);
            byte[] hash = pbkdf2(rawPassword.toCharArray(), salt);
            return Base64.getEncoder().encodeToString(salt) + ":" + Base64.getEncoder().encodeToString(hash);
        } catch (Exception e) {
            throw new IllegalStateException("Password hashing failed", e);
        }
    }

    public boolean verifyPassword(String rawPassword, String stored) {
        try {
            String[] parts = stored.split(":");
            if (parts.length != 2) return false;
            byte[] salt = Base64.getDecoder().decode(parts[0]);
            byte[] expected = Base64.getDecoder().decode(parts[1]);
            byte[] actual = pbkdf2(rawPassword.toCharArray(), salt);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            return false;
        }
    }

    private byte[] pbkdf2(char[] password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password, salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    }

    private record UserRow(long id, long tenantId, String username, String displayName, String passwordHash, String roleCode, String status) {}
}
