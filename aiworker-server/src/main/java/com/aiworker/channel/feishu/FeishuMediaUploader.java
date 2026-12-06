package com.aiworker.channel.feishu;

import com.lark.oapi.Client;
import com.lark.oapi.service.im.v1.model.CreateFileReq;
import com.lark.oapi.service.im.v1.model.CreateFileReqBody;
import com.lark.oapi.service.im.v1.model.CreateFileResp;
import com.lark.oapi.service.im.v1.model.CreateImageReq;
import com.lark.oapi.service.im.v1.model.CreateImageReqBody;
import com.lark.oapi.service.im.v1.model.CreateImageResp;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.aiworker.channel.media.ImageCompressor;
import com.aiworker.channel.media.MediaSizeDecision;
import com.aiworker.channel.media.MediaSource;
import com.aiworker.channel.media.MediaUploadException;
import com.aiworker.channel.media.MediaUploadRequest;
import com.aiworker.channel.media.MediaUploadResult;
import com.aiworker.channel.media.MediaUploader;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLConnection;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/**
 * Feishu implementation of {@link MediaUploader}. Routes through the
 * {@code oapi-sdk} so {@code tenant_access_token}, multipart framing,
 * retries, and domain (feishu / lark) are all handled by the SDK —
 * no hand-rolled HTTP for any new send path.
 *
 * <p>Flow:
 * <ol>
 *   <li>Resolve the {@link MediaSource} into bytes (in-memory for
 *       URL/Path sources are normalised the same way the SDK needs).</li>
 *   <li>Consult {@link FeishuSizePolicy}. If the decision rejects,
 *       throw {@link MediaUploadException}. If it downgrades, switch
 *       to the file endpoint and carry the user-facing note on the
 *       result.</li>
 *   <li>If still {@code image} and oversized but under hard ceiling,
 *       run {@link ImageCompressor} so the original payload fits.</li>
 *   <li>Stage to a temp file (the SDK signatures take
 *       {@code java.io.File}, not streams), invoke the right SDK
 *       endpoint, then delete the temp file in {@code finally}.</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FeishuMediaUploader implements MediaUploader {

    /**
     * Cap on the bytes a {@link MediaSource.RemoteUrl} fetch may yield.
     * Same as Feishu's hard {@link FeishuSizePolicy#FILE_MAX_BYTES file
     * ceiling} — beyond this the size policy will reject anyway, so no
     * point downloading more.
     */
    private static final long REMOTE_FETCH_MAX_BYTES = FeishuSizePolicy.FILE_MAX_BYTES;

    /** Connection + per-request fetch timeout for {@link MediaSource.RemoteUrl}. */
    private static final Duration REMOTE_FETCH_TIMEOUT = Duration.ofSeconds(30);

    /**
     * Upload attempts per payload. The SDK already sets a 30s request timeout;
     * one retry covers the common transient cases (Wi-Fi handover, Feishu
     * rate limiting, a one-off 5xx) without risking a duplicate-send UX when
     * the failure is a genuine rejection. A retried upload may leave an
     * orphaned media object when the first attempt actually landed — that is
     * harmless (media is keyed, not user-visible) and cheaper than telling the
     * user to resend the file.
     */
    private static final int UPLOAD_MAX_ATTEMPTS = 2;

    /** Base backoff between upload attempts; overridable in tests. */
    long uploadRetryBackoffMs = 300L;

    /** Feishu rate-limit / frequency-control business codes. */
    private static final java.util.Set<Integer> TRANSIENT_SDK_CODES =
            java.util.Set.of(99991400, 99991401, 99991403);

    /**
     * Extension → SDK {@code file_type} for the file endpoint. Anything
     * not on this list maps to {@code stream} (the SDK's catch-all).
     * Image extensions are intentionally absent — images go through
     * the image endpoint, not file.
     */
    private static final Map<String, String> EXT_TO_FILE_TYPE = Map.of(
            "pdf", "pdf",
            "doc", "doc",
            "docx", "doc",
            "xls", "xls",
            "xlsx", "xls",
            "ppt", "ppt",
            "pptx", "ppt",
            "mp4", "mp4",
            "opus", "opus"
    );

    private final FeishuClientFactory clientFactory;
    private final FeishuSizePolicy sizePolicy;

    /** Lazily-built HTTP client for {@link MediaSource.RemoteUrl} fetches. */
    private volatile HttpClient httpClient;

    @Override
    public String channelType() {
        return "feishu";
    }

    @Override
    public MediaUploadResult upload(MediaUploadRequest request) throws MediaUploadException {
        byte[] bytes = resolveBytes(request.source(), request.fileName());

        // ---- Apply size policy. May reject, downgrade, or pass.
        MediaSizeDecision decision = sizePolicy.evaluate(
                bytes.length, request.mediaType(), request.contentType());
        if (decision.rejected()) {
            throw new MediaUploadException(decision.rejectReason());
        }
        String effectiveType = decision.finalMediaType();

        // ---- For images, give the compressor a chance before upload
        if ("image".equals(effectiveType) && bytes.length > FeishuSizePolicy.IMAGE_MAX_BYTES / 2) {
            // Pre-emptive compression when the image is in the upper
            // half of the 10 MB window — keeps a margin against
            // transient size growth from JPEG re-encoding.
            bytes = ImageCompressor.compressIfNeeded(bytes, request.fileName(), FeishuSizePolicy.IMAGE_MAX_BYTES);
            if (bytes.length > FeishuSizePolicy.IMAGE_MAX_BYTES) {
                // Compression couldn't get under — fall through to the
                // file endpoint instead of failing outright.
                log.warn("[feishu-upload] {} image still {}KB after compression — downgrading to file",
                        request.fileName(), bytes.length / 1024);
                effectiveType = "file";
                decision = MediaSizeDecision.downgradeTo("file",
                        "图片压缩后仍超过 10MB，已转为文件形式发送");
            }
        }

        Path tempFile = null;
        try {
            tempFile = stageToTempFile(bytes, request.fileName());
            File asFile = tempFile.toFile();
            Client client = clientFactory.client(request.channelId());

            String uploadType = effectiveType;
            String mediaId = switch (uploadType) {
                case "image" -> uploadWithRetry(request.fileName(), "im.image.create",
                        () -> uploadImage(client, asFile));
                case "audio", "video", "file" -> uploadWithRetry(request.fileName(), "im.file.create",
                        () -> uploadFile(client, asFile, uploadType, request.fileName(),
                                request.contentType(), request.durationMillis()));
                default -> throw new MediaUploadException(
                        "Unsupported mediaType: " + uploadType);
            };

            return new MediaUploadResult(mediaId, effectiveType, decision.downgradeNote());

        } catch (MediaUploadException e) {
            throw e;
        } catch (Exception e) {
            throw new MediaUploadException(
                    "Feishu upload failed for " + request.fileName() + ": " + e.getMessage(), e);
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignore) {
                    // tmpdir cleanup is best-effort
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Retry policy
    // ------------------------------------------------------------------

    /** Marks failures worth retrying; anything else (validation, permissions) is terminal. */
    static final class TransientUploadException extends MediaUploadException {
        TransientUploadException(String message) {
            super(message);
        }
    }

    /**
     * Run one upload attempt chain. Transient failures (SDK rate-limit codes,
     * network/timeout exceptions) get one more attempt with linear backoff;
     * size/format rejections and other business errors are surfaced
     * immediately. Package-private + injectable backoff so the retry matrix is
     * testable without a live SDK.
     */
    String uploadWithRetry(String fileName, String op,
                           java.util.concurrent.Callable<String> attempt) throws Exception {
        Exception last = null;
        for (int i = 1; i <= UPLOAD_MAX_ATTEMPTS; i++) {
            try {
                return attempt.call();
            } catch (MediaUploadException e) {
                if (!(e instanceof TransientUploadException)) {
                    throw e;
                }
                last = e;
            } catch (Exception e) {
                // SDK network errors / timeouts / IO on the staged file
                last = e;
            }
            if (i < UPLOAD_MAX_ATTEMPTS) {
                log.warn("[feishu-upload] {} attempt {}/{} failed ({}); retrying",
                        op, i, UPLOAD_MAX_ATTEMPTS, last.getMessage());
                try {
                    Thread.sleep(uploadRetryBackoffMs * i);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw last;
                }
            }
        }
        throw last;
    }

    /** Build the right exception kind for an SDK failure response. */
    private static MediaUploadException sdkFailure(String op, int code, String msg) {
        String text = formatSdkError(op, code, msg);
        return TRANSIENT_SDK_CODES.contains(code)
                ? new TransientUploadException(text)
                : new MediaUploadException(text);
    }

    // ------------------------------------------------------------------
    // SDK endpoint calls
    // ------------------------------------------------------------------

    private String uploadImage(Client client, File file) throws Exception {
        CreateImageReq req = CreateImageReq.newBuilder()
                .createImageReqBody(CreateImageReqBody.newBuilder()
                        .imageType("message")
                        .image(file)
                        .build())
                .build();
        CreateImageResp resp = client.im().v1().image().create(req);
        if (!resp.success()) {
            throw sdkFailure("im.image.create", resp.getCode(), resp.getMsg());
        }
        return resp.getData().getImageKey();
    }

    private String uploadFile(Client client, File file, String effectiveType, String fileName,
                              String contentType, Integer durationMillis) throws Exception {
        String fileType = resolveFileType(effectiveType, fileName, contentType);
        CreateFileReqBody.Builder body = CreateFileReqBody.newBuilder()
                .fileType(fileType)
                .fileName(fileName)
                .file(file);
        if (durationMillis != null && durationMillis > 0) {
            body.duration(durationMillis);
        }
        CreateFileReq req = CreateFileReq.newBuilder()
                .createFileReqBody(body.build())
                .build();
        CreateFileResp resp = client.im().v1().file().create(req);
        if (!resp.success()) {
            throw sdkFailure("im.file.create", resp.getCode(), resp.getMsg());
        }
        return resp.getData().getFileKey();
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /**
     * Map (effectiveType, fileName, contentType) → SDK {@code file_type}
     * accepted by the {@code /im/v1/files} endpoint. The SDK enforces a
     * closed set; unknown values are rejected with code 230003.
     */
    private static String resolveFileType(String effectiveType, String fileName, String contentType) {
        if ("audio".equals(effectiveType)) {
            return "opus";
        }
        if ("video".equals(effectiveType)) {
            return "mp4";
        }
        // effectiveType == "file" — derive from extension, fall back to stream
        String ext = extensionOf(fileName);
        if (ext != null) {
            String mapped = EXT_TO_FILE_TYPE.get(ext);
            if (mapped != null) return mapped;
        }
        // Some content-types carry a hint (e.g. application/pdf)
        if (contentType != null) {
            String ct = contentType.toLowerCase(Locale.ROOT);
            if (ct.contains("pdf")) return "pdf";
            if (ct.contains("msword") || ct.contains("wordprocessing")) return "doc";
            if (ct.contains("excel") || ct.contains("spreadsheet")) return "xls";
            if (ct.contains("powerpoint") || ct.contains("presentation")) return "ppt";
        }
        return "stream";
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) return null;
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) return null;
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private byte[] resolveBytes(MediaSource source, String fileName) throws MediaUploadException {
        try {
            return switch (source) {
                case MediaSource.Bytes b -> b.data();
                case MediaSource.LocalPath p -> Files.readAllBytes(p.path());
                case MediaSource.RemoteUrl u -> fetchRemote(u.url());
            };
        } catch (MediaUploadException e) {
            throw e;
        } catch (IOException e) {
            throw new MediaUploadException(
                    "Failed to read media source for " + fileName + ": " + e.getMessage(), e);
        }
    }

    private byte[] fetchRemote(String url) throws MediaUploadException {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(REMOTE_FETCH_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<InputStream> resp = httpClient()
                    .send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() / 100 != 2) {
                throw new MediaUploadException(
                        "Remote fetch " + url + " returned HTTP " + resp.statusCode());
            }
            try (InputStream is = resp.body()) {
                return readCapped(is, REMOTE_FETCH_MAX_BYTES, url);
            }
        } catch (MediaUploadException e) {
            throw e;
        } catch (Exception e) {
            throw new MediaUploadException(
                    "Failed to fetch remote media " + url + ": " + e.getMessage(), e);
        }
    }

    /**
     * Read at most {@code cap} bytes from {@code in}. Throws if the
     * stream still has more — we never load oversized remote payloads
     * into memory, since the size policy would reject them anyway.
     */
    private static byte[] readCapped(InputStream in, long cap, String urlForError) throws IOException, MediaUploadException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > cap) {
                throw new MediaUploadException(
                        "Remote media " + urlForError + " exceeds " + cap + " bytes — aborted partial read");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private HttpClient httpClient() {
        HttpClient c = this.httpClient;
        if (c != null) return c;
        synchronized (this) {
            c = this.httpClient;
            if (c == null) {
                c = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build();
                this.httpClient = c;
            }
        }
        return c;
    }

    private static Path stageToTempFile(byte[] bytes, String fileName) throws IOException {
        // Preserve extension so the SDK and Feishu server can sniff
        // content type. Strip path separators from the suggested name.
        String safeName = fileName == null ? "upload" : fileName.replaceAll("[/\\\\]", "_");
        Path tmp = Files.createTempFile("feishu-upload-", "-" + safeName);
        Files.copy(new java.io.ByteArrayInputStream(bytes), tmp, StandardCopyOption.REPLACE_EXISTING);
        return tmp;
    }

    private static String formatSdkError(String op, int code, String msg) {
        return op + " failed (code=" + code + ", msg=" + msg + ")";
    }

    /** Reserved for future inference if request.contentType is null and source is a path. */
    @SuppressWarnings("unused")
    private static String sniffContentType(Path path) {
        try {
            String type = Files.probeContentType(path);
            if (type != null) return type;
        } catch (IOException ignore) {
            // fall through
        }
        return URLConnection.guessContentTypeFromName(path.getFileName().toString());
    }
}
