package com.datamodeling.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM envelope cipher for datasource credentials at rest.
 * Rejects built-in fallback key in production/strict mode and supports previous-key decryption for rotation.
 */
@Component
public class SecretCipher {

    private static final Logger log = LoggerFactory.getLogger(SecretCipher.class);
    static final String DEV_FALLBACK_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec keySpec;
    private final SecretKeySpec previousKeySpec;
    private final String keyVersion;
    private final SecureRandom secureRandom = new SecureRandom();

    @Autowired
    public SecretCipher(
            @Value("${datamodeling.crypto.master-key-base64:}") String masterKeyBase64,
            @Value("${datamodeling.crypto.previous-master-key-base64:}") String previousMasterKeyBase64,
            @Value("${datamodeling.crypto.key-version:v1}") String keyVersion,
            @Value("${datamodeling.crypto.allow-dev-fallback-key:false}") boolean allowDevFallbackKey,
            Environment environment
    ) {
        this(masterKeyBase64, previousMasterKeyBase64, keyVersion,
                !(allowDevFallbackKey || (environment != null && environment.acceptsProfiles(Profiles.of("dev", "test")))));
    }

    public SecretCipher(String masterKeyBase64, String previousMasterKeyBase64, String keyVersion, boolean rejectFallback) {
        boolean isBlank = masterKeyBase64 == null || masterKeyBase64.isBlank();
        boolean isFallback = isBlank || DEV_FALLBACK_KEY.equals(masterKeyBase64);
        if (isFallback && rejectFallback) {
            throw new IllegalStateException(
                    "禁止使用未配置或内置默认 AES 主密钥，请通过环境变量 DM_MASTER_KEY_BASE64 注入 32 字节 Base64 密钥（仅 dev/test profile 允许开发默认密钥）");
        }
        String effectiveKey = isBlank ? DEV_FALLBACK_KEY : masterKeyBase64;
        if (isFallback) {
            log.warn("Using built-in development fallback AES master key (dev/test mode only). In production, MUST inject DM_MASTER_KEY_BASE64.");
        }
        this.keySpec = decodeKeySpec(effectiveKey, "master-key-base64", rejectFallback);
        this.previousKeySpec = (previousMasterKeyBase64 == null || previousMasterKeyBase64.isBlank())
                ? null : decodeKeySpec(previousMasterKeyBase64, "previous-master-key-base64", false);
        this.keyVersion = keyVersion;
    }

    private static SecretKeySpec decodeKeySpec(String base64, String label, boolean enforceEntropy) {
        byte[] raw = Base64.getDecoder().decode(base64);
        if (raw.length != 32) {
            throw new IllegalArgumentException(label + " must decode to 32 bytes for AES-256-GCM");
        }
        if (enforceEntropy) {
            java.util.Set<Byte> distinct = new java.util.HashSet<>();
            for (byte b : raw) {
                distinct.add(b);
            }
            if (distinct.size() < 8) {
                throw new IllegalStateException(
                        label + " 熵值过低（弱密钥），生产环境请使用随机生成的 32 字节强密钥");
            }
        }
        return new SecretKeySpec(raw, "AES");
    }

    public String keyVersion() {
        return keyVersion;
    }

    public String encrypt(String plaintext) {
        if (plaintext == null) {
            return "";
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buf = ByteBuffer.allocate(iv.length + ciphertext.length);
            buf.put(iv);
            buf.put(ciphertext);
            return Base64.getEncoder().encodeToString(buf.array());
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt secret", e);
        }
    }

    public String decrypt(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return "";
        }
        try {
            return decryptWithKey(encoded, keySpec);
        } catch (Exception primaryEx) {
            if (previousKeySpec != null) {
                try {
                    return decryptWithKey(encoded, previousKeySpec);
                } catch (Exception ignored) {
                    // fall through to primary error
                }
            }
            throw new IllegalStateException("Failed to decrypt secret", primaryEx);
        }
    }

    private String decryptWithKey(String encoded, SecretKeySpec spec) throws Exception {
        byte[] combined = Base64.getDecoder().decode(encoded);
        byte[] iv = new byte[IV_BYTES];
        byte[] ciphertext = new byte[combined.length - IV_BYTES];
        System.arraycopy(combined, 0, iv, 0, IV_BYTES);
        System.arraycopy(combined, IV_BYTES, ciphertext, 0, ciphertext.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, spec, new GCMParameterSpec(TAG_BITS, iv));
        byte[] plain = cipher.doFinal(ciphertext);
        return new String(plain, StandardCharsets.UTF_8);
    }
}
