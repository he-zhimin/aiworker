package com.aiworker.security.credentials;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CredentialCipherTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef";

    private final CredentialCipher cipher = new CredentialCipher("", KEY);

    @Test
    void encryptThenDecryptRoundTrip() {
        String encrypted = cipher.encrypt("glpat-abcdefghijklmnop");
        assertNotNull(encrypted);
        assertNotEquals("glpat-abcdefghijklmnop", encrypted);
        assertEquals("glpat-abcdefghijklmnop", cipher.decrypt(encrypted));
    }

    @Test
    void blankPlaintextEncryptsToNull() {
        assertNull(cipher.encrypt(null));
        assertNull(cipher.encrypt("   "));
    }

    @Test
    void maskKeepsOnlyEdges() {
        assertEquals("gl****mnop", cipher.mask("glpat-abcdefghijklmnop"));
        assertEquals("****", cipher.mask("abcd"));
        assertEquals("mnop", cipher.fingerprint("glpat-abcdefghijklmnop"));
    }

    @Test
    void isMaskedDetectsMaskedEcho() {
        assertTrue(cipher.isMasked("****abcd"));
        assertTrue(cipher.isMasked("••••abcd"));
        assertFalse(cipher.isMasked("glpat-abc"));
    }

    @Test
    void encryptWithoutKeyThrowsConfiguredMessage() {
        CredentialCipher unconfigured = new CredentialCipher("", "");
        assertFalse(unconfigured.configured());
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> unconfigured.encrypt("token"));
        assertTrue(error.getMessage().contains("AIWORKER_CREDENTIAL_ENCRYPT_KEY"));
        assertNull(unconfigured.decrypt("deadbeef"));
    }

    @Test
    void decryptGarbageReturnsNullInsteadOfThrowing() {
        assertNull(cipher.decrypt("not-a-hex-string"));
        assertNull(cipher.decrypt(""));
        assertNull(cipher.decrypt(null));
    }
}
