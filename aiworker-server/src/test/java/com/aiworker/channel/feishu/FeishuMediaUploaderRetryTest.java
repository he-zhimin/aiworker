package com.aiworker.channel.feishu;

import com.aiworker.channel.media.MediaUploadException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

/**
 * Pin the upload retry policy: one retry for transient failures (SDK rate
 * limit, network timeout), none for business rejections. Oversized files are
 * rejected by {@code FeishuSizePolicy} before this point, so the retry loop
 * must never mask a terminal error behind an extra upload attempt.
 */
class FeishuMediaUploaderRetryTest {

    private FeishuMediaUploader uploader;

    @BeforeEach
    void setUp() {
        uploader = new FeishuMediaUploader(
                mock(FeishuClientFactory.class), mock(FeishuSizePolicy.class));
        uploader.uploadRetryBackoffMs = 0L;
    }

    @Test
    @DisplayName("transient failure is retried once and can succeed")
    void transientFailureIsRetried() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        String result = uploader.uploadWithRetry("a.png", "im.image.create", () -> {
            if (calls.incrementAndGet() == 1) {
                throw new FeishuMediaUploader.TransientUploadException("code=99991400");
            }
            return "img_key";
        });

        assertEquals("img_key", result);
        assertEquals(2, calls.get());
    }

    @Test
    @DisplayName("business rejection is terminal — no second attempt")
    void businessRejectionIsNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        MediaUploadException error = assertThrows(MediaUploadException.class, () ->
                uploader.uploadWithRetry("a.png", "im.image.create", () -> {
                    calls.incrementAndGet();
                    throw new MediaUploadException("file_type invalid");
                }));

        assertEquals("file_type invalid", error.getMessage());
        assertEquals(1, calls.get());
    }

    @Test
    @DisplayName("network error is retried, then its last occurrence surfaces")
    void networkErrorSurfacesAfterRetry() {
        AtomicInteger calls = new AtomicInteger();
        IOException error = assertThrows(IOException.class, () ->
                uploader.uploadWithRetry("a.pdf", "im.file.create", () -> {
                    calls.incrementAndGet();
                    throw new IOException("read timed out");
                }));

        assertEquals("read timed out", error.getMessage());
        assertEquals(2, calls.get(), "max attempts is 2");
    }

    @Test
    @DisplayName("first-try success performs a single attempt")
    void successDoesNotRetry() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        assertEquals("file_key", uploader.uploadWithRetry("a.pdf", "im.file.create", () -> {
            calls.incrementAndGet();
            return "file_key";
        }));
        assertEquals(1, calls.get());
    }
}