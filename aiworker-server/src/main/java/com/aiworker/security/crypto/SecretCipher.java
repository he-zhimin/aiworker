package com.aiworker.security.crypto;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM at-rest encryption for stored secrets (currently provider API keys).
 * <p>
 * Stored values carry the {@value #ENCRYPTED_PREFIX} prefix so the format is
 * self-describing: legacy plaintext rows (seed data, pre-upgrade data) are
 * returned unchanged on read and transparently encrypted on the next write.
 * <p>
 * Master key resolution: {@code AIWORKER_SECRET_KEY} first; otherwise the
 * existing {@code aiworker.datasource.encrypt-key} so a deployment keeps one
 * rotation key instead of two. The legacy built-in default still works (with a
 * loud warning) so existing installs keep starting — set {@code AIWORKER_SECRET_KEY}
 * in production to move off it. An explicitly configured key shorter than
 * {@value #MIN_KEY_LENGTH} characters aborts startup instead of silently
 * deriving a weak key.
 */
@Component
public class SecretCipher {

    public static final String ENCRYPTED_PREFIX = "enc:v1:";
    private static final Logger log = LoggerFactory.getLogger(SecretCipher.class);
    private static final String LEGACY_DEFAULT_KEY = "aiworker@2024Key!";
    private static final int MIN_KEY_LENGTH = 16;
    private static final int IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    public SecretCipher(@Value("${AIWORKER_SECRET_KEY:}") String explicitKey,
                        @Value("${aiworker.datasource.encrypt-key:" + LEGACY_DEFAULT_KEY + "}") String fallbackKey) {
        String master;
        if (explicitKey != null && !explicitKey.isBlank()) {
            master = explicitKey.trim();
            if (master.length() < MIN_KEY_LENGTH) {
                throw new IllegalStateException("AIWORKER_SECRET_KEY 太短：至少需要 " + MIN_KEY_LENGTH
                        + " 个字符（当前长度: " + master.length() + "）");
            }
        } else if (fallbackKey != null && !fallbackKey.isBlank()) {
            master = fallbackKey.trim();
            if (master.equals(LEGACY_DEFAULT_KEY)) {
                log.warn("SecretCipher 正在使用内置默认主密钥，生产环境请设置 AIWORKER_SECRET_KEY（或显式配置 aiworker.datasource.encrypt-key）");
            }
        } else {
            throw new IllegalStateException("未配置加密主密钥：设置环境变量 AIWORKER_SECRET_KEY"
                    + "（也兼容 aiworker.datasource.encrypt-key）");
        }
        this.key = new SecretKeySpec(sha256(master), "AES");
    }

    /** Encrypts plaintext. Blank input and already-encrypted values pass through unchanged. */
    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank() || isEncrypted(plaintext)) {
            return plaintext;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(cipherText, 0, payload, iv.length, cipherText.length);
            return ENCRYPTED_PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("API Key 加密失败: " + e.getMessage(), e);
        }
    }

    /**
     * Decrypts a stored value. Plaintext (legacy) values pass through unchanged.
     *
     * @throws IllegalStateException when the value is encrypted but the current
     *                               master key cannot open it — callers surface an
     *                               actionable message; the ciphertext is never
     *                               included in the exception.
     */
    public String decrypt(String stored) {
        if (stored == null || stored.isBlank() || !isEncrypted(stored)) {
            return stored;
        }
        try {
            byte[] payload = Base64.getDecoder().decode(stored.substring(ENCRYPTED_PREFIX.length()));
            if (payload.length <= IV_LENGTH) {
                throw new GeneralSecurityException("payload too short");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, payload, 0, IV_LENGTH));
            byte[] plain = cipher.doFinal(payload, IV_LENGTH, payload.length - IV_LENGTH);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new IllegalStateException("API Key 解密失败：当前主密钥无法解密该记录"
                    + "（可能更换过 AIWORKER_SECRET_KEY）。请重新填写该 Provider 的 API Key。", e);
        }
    }

    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(ENCRYPTED_PREFIX);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}