package com.aiworker.security.credentials;

import cn.hutool.crypto.SecureUtil;
import cn.hutool.crypto.symmetric.AES;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Encrypts repository credentials before they are stored.
 * <p>
 * The key is never compiled in: it is read from {@code aiworker.credential.encrypt-key}
 * with a fallback to the existing {@code aiworker.datasource.encrypt-key}. When neither
 * is configured, writes are rejected instead of silently encrypting with a zero key.
 */
@Component
public class CredentialCipher {

    private static final int MIN_KEY_LENGTH = 16;
    private static final String MASK = "****";
    private static final String MASK_UNICODE = "••••";

    private final String credentialKey;
    private final String datasourceKey;

    @Autowired
    public CredentialCipher(
            @Value("${aiworker.credential.encrypt-key:}") String credentialKey,
            @Value("${aiworker.datasource.encrypt-key:}") String datasourceKey) {
        this.credentialKey = credentialKey;
        this.datasourceKey = datasourceKey;
    }

    /** True when a usable key is configured. */
    public boolean configured() {
        return resolvedKey() != null;
    }

    /** Encrypts a plaintext credential into hex. Blank values return null. */
    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) return null;
        return aes(requireKey()).encryptHex(plaintext);
    }

    /** Decrypts a hex ciphertext. Returns null for missing/invalid data or an absent key. */
    public String decrypt(String cipherHex) {
        if (cipherHex == null || cipherHex.isBlank()) return null;
        String key = resolvedKey();
        if (key == null) return null;
        try {
            return aes(key).decryptStr(cipherHex);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Masks the middle of a credential, keeping two leading and four trailing characters. */
    public String mask(String plaintext) {
        if (plaintext == null) return null;
        int length = plaintext.length();
        if (length <= 8) return "*".repeat(length);
        return plaintext.substring(0, 2) + MASK + plaintext.substring(length - 4);
    }

    /** Last four characters, used as a display fingerprint. */
    public String fingerprint(String plaintext) {
        if (plaintext == null || plaintext.length() <= 4) return plaintext;
        return plaintext.substring(plaintext.length() - 4);
    }

    /** True when the incoming value looks like a masked value echoed back by the UI. */
    public boolean isMasked(String incoming) {
        if (incoming == null) return false;
        return incoming.contains(MASK) || incoming.contains(MASK_UNICODE);
    }

    private String requireKey() {
        String key = resolvedKey();
        if (key == null) {
            throw new IllegalStateException("credential encrypt key not configured: set "
                    + "AIWORKER_CREDENTIAL_ENCRYPT_KEY or AIWORKER_DATASOURCE_ENCRYPT_KEY (min "
                    + MIN_KEY_LENGTH + " chars)");
        }
        return key;
    }

    private String resolvedKey() {
        String key = firstNonBlank(credentialKey, datasourceKey);
        if (key == null || key.length() < MIN_KEY_LENGTH) return null;
        return key;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return null;
    }

    private static AES aes(String key) {
        byte[] keyBytes = Arrays.copyOf(key.getBytes(StandardCharsets.UTF_8), 16);
        return SecureUtil.aes(keyBytes);
    }
}
