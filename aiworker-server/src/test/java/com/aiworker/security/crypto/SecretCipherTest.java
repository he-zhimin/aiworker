package com.aiworker.security.crypto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SecretCipherTest {

    private final SecretCipher cipher = new SecretCipher("", "unit-test-secret-key");

    @Test
    @DisplayName("encrypt/decrypt round-trip preserves the value and marks the payload")
    void roundTrip() {
        String plain = "sk-abcdefghijklmnopqrstuvwxyz-0123456789";

        String stored = cipher.encrypt(plain);

        assertTrue(SecretCipher.isEncrypted(stored));
        assertTrue(stored.startsWith(SecretCipher.ENCRYPTED_PREFIX));
        assertNotEquals(plain, stored);
        assertFalse(stored.contains(plain));
        assertEquals(plain, cipher.decrypt(stored));
    }

    @Test
    @DisplayName("A fresh IV per call: identical plaintexts produce different ciphertexts")
    void freshIvPerCall() {
        String plain = "sk-same-key";
        assertNotEquals(cipher.encrypt(plain), cipher.encrypt(plain));
    }

    @Test
    @DisplayName("Legacy plaintext reads pass through and is encrypted on the next write")
    void legacyPlaintextPassthrough() {
        String legacy = "sk-legacy-plaintext";

        assertEquals(legacy, cipher.decrypt(legacy));
        String stored = cipher.encrypt(legacy);
        assertNotEquals(legacy, stored);
        assertEquals(legacy, cipher.decrypt(stored));
    }

    @Test
    @DisplayName("Null and blank values pass through")
    void nullAndBlankPassThrough() {
        assertNull(cipher.encrypt(null));
        assertNull(cipher.decrypt(null));
        assertEquals("", cipher.encrypt(""));
        assertEquals("  ", cipher.decrypt("  "));
    }

    @Test
    @DisplayName("A different master key fails decryption with an actionable, ciphertext-free error")
    void wrongKeyFailsActionably() {
        String stored = cipher.encrypt("sk-secret-value");
        SecretCipher other = new SecretCipher("", "another-secret-key");

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> other.decrypt(stored));

        assertTrue(ex.getMessage().contains("AIWORKER_SECRET_KEY"));
        assertFalse(ex.getMessage().contains("sk-secret-value"));
        assertFalse(ex.getMessage().contains(stored));
    }

    @Test
    @DisplayName("Tampered ciphertext fails decryption (GCM integrity check)")
    void tamperedCiphertextRejected() {
        String stored = cipher.encrypt("sk-secret-value");
        char last = stored.charAt(stored.length() - 1);
        String tampered = stored.substring(0, stored.length() - 1) + (last == 'A' ? 'B' : 'A');

        assertThrows(IllegalStateException.class, () -> cipher.decrypt(tampered));
    }

    @Test
    @DisplayName("Explicitly configured master key shorter than 16 chars aborts construction")
    void shortExplicitKeyRejected() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new SecretCipher("short", "unit-test-secret-key"));

        assertTrue(ex.getMessage().contains("AIWORKER_SECRET_KEY"));
        assertTrue(ex.getMessage().contains("当前长度: 5"));
    }

    @Test
    @DisplayName("No key at all (explicit and fallback blank) aborts construction")
    void missingKeyRejected() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new SecretCipher("", ""));

        assertTrue(ex.getMessage().contains("AIWORKER_SECRET_KEY"));
    }
}