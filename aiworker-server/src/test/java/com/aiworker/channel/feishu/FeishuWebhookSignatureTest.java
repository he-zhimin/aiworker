package com.aiworker.channel.feishu;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.aiworker.channel.ChannelMessageRouter;
import com.aiworker.channel.model.ChannelEntity;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

/**
 * P2.5 飞书 webhook 验签 / AES 解密 / 重放窗口。
 */
class FeishuWebhookSignatureTest {

    private static final String ENCRYPT_KEY = "test-encrypt-key";

    private FeishuChannelAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = adapterWith("{}");
    }

    private FeishuChannelAdapter adapterWith(String extraConfig) {
        ChannelEntity ch = new ChannelEntity();
        ch.setId(1L);
        ch.setName("feishu-test");
        ch.setChannelType("feishu");
        String extra = "{}".equals(extraConfig) ? "" : "," + extraConfig.substring(1, extraConfig.length() - 1);
        ch.setConfigJson("{\"app_id\":\"cli_x\",\"app_secret\":\"sec\",\"encrypt_key\":\""
                + ENCRYPT_KEY + "\"" + extra + "}");
        return new FeishuChannelAdapter(ch, mock(ChannelMessageRouter.class), new ObjectMapper());
    }

    @Test
    void validSignatureProcessesUrlVerification() {
        String body = "{\"type\":\"url_verification\",\"challenge\":\"abc\"}";
        String ts = secondsNow();
        String nonce = "n1";

        Map<String, Object> resp = adapter.handleWebhookRaw(body, ts, nonce, sign(ts, nonce, body));

        assertEquals("abc", resp.get("challenge"));
    }

    @Test
    void badSignatureIsRejected() {
        String body = "{\"type\":\"url_verification\",\"challenge\":\"abc\"}";
        String ts = secondsNow();

        FeishuWebhookAuthException e = assertThrows(FeishuWebhookAuthException.class,
                () -> adapter.handleWebhookRaw(body, ts, "n1", "deadbeef"));
        assertEquals("signature mismatch", e.getMessage());
    }

    @Test
    void missingSignatureHeadersAreRejected() {
        String body = "{\"type\":\"url_verification\",\"challenge\":\"abc\"}";

        assertThrows(FeishuWebhookAuthException.class,
                () -> adapter.handleWebhookRaw(body, null, null, null));
    }

    @Test
    void staleTimestampIsRejectedAsReplay() {
        String body = "{\"type\":\"url_verification\",\"challenge\":\"abc\"}";
        String stale = String.valueOf(System.currentTimeMillis() / 1000L - 600L);

        FeishuWebhookAuthException e = assertThrows(FeishuWebhookAuthException.class,
                () -> adapter.handleWebhookRaw(body, stale, "n1", sign(stale, "n1", body)));
        assertEquals("timestamp outside replay window", e.getMessage());
    }

    @Test
    void encryptedPayloadIsDecrypted() throws Exception {
        String inner = "{\"type\":\"url_verification\",\"challenge\":\"enc-abc\"}";
        String body = "{\"encrypt\":\"" + encrypt(inner) + "\"}";
        String ts = secondsNow();

        Map<String, Object> resp = adapter.handleWebhookRaw(body, ts, "n2", sign(ts, "n2", body));

        assertEquals("enc-abc", resp.get("challenge"));
    }

    @Test
    void tamperedCiphertextFailsClosedAfterValidSignature() throws Exception {
        String inner = "{\"type\":\"url_verification\",\"challenge\":\"enc-abc\"}";
        String encrypted = encrypt(inner);
        // 翻转末位字符：签名按篡改后的 body 重算，因此只有解密能拦住它。
        char last = encrypted.charAt(encrypted.length() - 1);
        String tampered = encrypted.substring(0, encrypted.length() - 1)
                + (last == 'A' ? 'B' : 'A');
        String body = "{\"encrypt\":\"" + tampered + "\"}";
        String ts = secondsNow();

        FeishuWebhookAuthException e = assertThrows(FeishuWebhookAuthException.class,
                () -> adapter.handleWebhookRaw(body, ts, "n3", sign(ts, "n3", body)));
        assertEquals("decryption failed", e.getMessage());
    }

    @Test
    void verificationTokenMismatchIsRejectedWhenConfigured() {
        FeishuChannelAdapter strict = adapterWith("{\"verification_token\":\"vt-1\"}");
        String body = "{\"header\":{\"event_type\":\"im.message.receive_v1\",\"token\":\"vt-2\"},"
                + "\"event\":{}}";
        String ts = secondsNow();

        FeishuWebhookAuthException e = assertThrows(FeishuWebhookAuthException.class,
                () -> strict.handleWebhookRaw(body, ts, "n4", sign(ts, "n4", body)));
        assertEquals("verification token mismatch", e.getMessage());
    }

    @Test
    void matchingVerificationTokenPasses() {
        FeishuChannelAdapter strict = adapterWith("{\"verification_token\":\"vt-1\"}");
        String body = "{\"header\":{\"event_type\":\"im.message.receive_v1\",\"token\":\"vt-1\"},"
                + "\"event\":{}}";
        String ts = secondsNow();

        Map<String, Object> resp = strict.handleWebhookRaw(body, ts, "n5", sign(ts, "n5", body));

        assertEquals(0, resp.get("code"));
    }

    // ------------------------------------------------------------------

    private static String secondsNow() {
        return String.valueOf(System.currentTimeMillis() / 1000L);
    }

    private static String sign(String timestamp, String nonce, String body) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((timestamp + nonce + ENCRYPT_KEY + body)
                            .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encrypt(String plain) throws Exception {
        byte[] key = MessageDigest.getInstance("SHA-256")
                .digest(ENCRYPT_KEY.getBytes(StandardCharsets.UTF_8));
        byte[] iv = new byte[16];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        byte[] cipherText = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] joined = new byte[iv.length + cipherText.length];
        System.arraycopy(iv, 0, joined, 0, iv.length);
        System.arraycopy(cipherText, 0, joined, iv.length, cipherText.length);
        return Base64.getEncoder().encodeToString(joined);
    }
}