package com.datamodeling.iam.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.iam.mapper.IamSessionMapper;
import com.datamodeling.iam.mapper.IamSessionMapper.ActiveSessionUserRow;
import com.datamodeling.iam.mapper.IamUserMapper;
import com.datamodeling.iam.model.entity.IamSessionEntity;
import com.datamodeling.iam.model.entity.IamUserEntity;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Optional;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final int PBKDF2_ITERATIONS = 65536;
    private static final int KEY_LENGTH_BITS = 256;

    private final IamUserMapper userMapper;
    private final IamSessionMapper sessionMapper;
    private final String bootstrapAdminPassword;
    private final Environment environment;
    private final SecureRandom secureRandom = new SecureRandom();

    @Autowired
    public AuthService(
            IamUserMapper userMapper,
            IamSessionMapper sessionMapper,
            @Value("${datamodeling.bootstrap.admin-password:}") String bootstrapAdminPassword,
            Environment environment
    ) {
        this.userMapper = userMapper;
        this.sessionMapper = sessionMapper;
        this.bootstrapAdminPassword = bootstrapAdminPassword;
        this.environment = environment;
    }

    public AuthService(IamUserMapper userMapper, IamSessionMapper sessionMapper, String bootstrapAdminPassword) {
        this(userMapper, sessionMapper, bootstrapAdminPassword, null);
    }

    public record UserInfo(long id, long tenantId, String username, String displayName, String roleCode) {}
    public record LoginResult(String token, UserInfo user) {}

    /**
     * Initializes an admin user only if none exists and a controlled bootstrap password
     * is explicitly provided via DM_INIT_ADMIN_PASSWORD (never generates or logs plaintext passwords).
     * In production (non-dev/test profiles), fails fast if no active TENANT_ADMIN exists and
     * DM_INIT_ADMIN_PASSWORD is missing or weak.
     */
    @PostConstruct
    public void seedDefaultAdmin() {
        boolean isDevOrTest = environment != null && environment.acceptsProfiles(Profiles.of("dev", "test"));
        Long adminCount = userMapper.selectCount(Wrappers.<IamUserEntity>lambdaQuery()
                .eq(IamUserEntity::getTenantId, 1L)
                .eq(IamUserEntity::getRoleCode, "TENANT_ADMIN")
                .eq(IamUserEntity::getStatus, "ACTIVE"));
        if (adminCount == null || adminCount == 0L) {
            if (bootstrapAdminPassword == null || bootstrapAdminPassword.isBlank()) {
                if (!isDevOrTest) {
                    throw new IllegalStateException(
                            "生产环境尚未初始化任何活跃 TENANT_ADMIN 账号，且未配置环境变量 DM_INIT_ADMIN_PASSWORD；"
                                    + "请通过受控密钥渠道注入至少 12 位强初始密码后重启");
                }
                log.warn("Bootstrap 'admin' account not found and DM_INIT_ADMIN_PASSWORD is not configured; "
                        + "skipping automatic admin creation (dev/test mode).");
                return;
            }
            if (!isDevOrTest && bootstrapAdminPassword.length() < 12) {
                throw new IllegalStateException(
                        "生产环境初始管理员密码 DM_INIT_ADMIN_PASSWORD 长度不得少于 12 位");
            }
            String hash = hashPassword(bootstrapAdminPassword);
            userMapper.insertIgnoreBootstrapAdmin(hash);
            log.info("Initialized bootstrap 'admin' account from controlled configuration");
        }
    }

    public LoginResult login(String username, String password) {
        IamUserEntity u = userMapper.selectOne(Wrappers.<IamUserEntity>lambdaQuery()
                .eq(IamUserEntity::getTenantId, 1L)
                .eq(IamUserEntity::getUsername, username.trim())
                .last("LIMIT 1"));

        if (u == null || !"ACTIVE".equals(u.getStatus()) || !verifyPassword(password, u.getPasswordHash())) {
            throw new DomainException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }

        String token = generateToken();
        LocalDateTime expiresAt = LocalDateTime.now().plusDays(7);
        IamSessionEntity session = new IamSessionEntity();
        session.setToken(token);
        session.setUserId(u.getId());
        session.setTenantId(u.getTenantId());
        session.setUsername(u.getUsername());
        session.setDisplayName(u.getDisplayName());
        session.setRoleCode(u.getRoleCode());
        session.setExpiresAt(expiresAt);
        sessionMapper.insert(session);

        return new LoginResult(token, new UserInfo(u.getId(), u.getTenantId(), u.getUsername(), u.getDisplayName(), u.getRoleCode()));
    }

    public Optional<UserInfo> resolveToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        ActiveSessionUserRow row = sessionMapper.selectActiveUserByToken(token.trim());
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(new UserInfo(row.getUserId(), row.getTenantId(), row.getUsername(), row.getDisplayName(), row.getRoleCode()));
    }

    public void logout(String token) {
        if (token != null && !token.isBlank()) {
            sessionMapper.deleteById(token.trim());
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
}
