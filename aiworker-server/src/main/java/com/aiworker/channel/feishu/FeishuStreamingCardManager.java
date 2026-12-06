package com.aiworker.channel.feishu;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lark.oapi.Client;
import com.lark.oapi.service.cardkit.v1.model.ContentCardElementReq;
import com.lark.oapi.service.cardkit.v1.model.ContentCardElementReqBody;
import com.lark.oapi.service.cardkit.v1.model.ContentCardElementResp;
import com.lark.oapi.service.cardkit.v1.model.CreateCardReq;
import com.lark.oapi.service.cardkit.v1.model.CreateCardReqBody;
import com.lark.oapi.service.cardkit.v1.model.CreateCardResp;
import com.lark.oapi.service.cardkit.v1.model.SettingsCardReq;
import com.lark.oapi.service.cardkit.v1.model.SettingsCardReqBody;
import com.lark.oapi.service.cardkit.v1.model.SettingsCardResp;
import com.lark.oapi.service.im.v1.model.CreateMessageReq;
import com.lark.oapi.service.im.v1.model.CreateMessageReqBody;
import com.lark.oapi.service.im.v1.model.CreateMessageResp;
import com.lark.oapi.service.im.v1.model.ReplyMessageReq;
import com.lark.oapi.service.im.v1.model.ReplyMessageReqBody;
import com.lark.oapi.service.im.v1.model.ReplyMessageResp;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Streaming-card lifecycle for the Feishu CardKit v1 API.
 *
 * <p>Flow per stream:
 * <ol>
 *   <li>{@link #createAndDeliver} — build a {@code streaming_mode=true}
 *       schema-2.0 card via {@code cardkit/v1/card.create}, then send
 *       it to the user via {@code im/v1/message.create} as an
 *       {@code interactive} message referencing the new {@code card_id}.
 *       Returns a session key used by subsequent calls.</li>
 *   <li>{@link #appendContent} — accumulate delta text and, when the
 *       throttle window permits or the caller forces a flush, push the
 *       current accumulator to the card's markdown element via
 *       {@code cardkit/v1/cardElement.content} with a monotonic
 *       sequence number.</li>
 *   <li>{@link #finishCard} — push the final full content one last
 *       time, then turn off {@code streaming_mode} via
 *       {@code cardkit/v1/card.settings} so the receiver UI stops
 *       showing the typing animation.</li>
 *   <li>{@link #failCard} — append an error marker to whatever was
 *       accumulated, then close streaming the same way.</li>
 * </ol>
 *
 * <p>Designed mirror-image to {@code DingTalkAICardManager}: same
 * create/append/finish/fail shape, same per-session throttling,
 * same activeSessions map for hand-off between threads. The
 * implementation is end-to-end {@code oapi-sdk} — no hand-rolled HTTP.
 *
 * <p>The four SDK call sites are {@code protected} so unit tests can
 * subclass and verify session/throttle behavior without booting a real
 * Feishu credential or hitting the network.
 */
@Slf4j
@Component
public class FeishuStreamingCardManager {

    /** Throttle window for {@link #appendContent}, ms — matches DingTalk AICard. */
    static final long THROTTLE_INTERVAL_MS = 500;

    /**
     * 窗口内的提前刷新阈值：未 force 的追加若在 500ms 内累计了这么多新字符，
     * 也立即推送一次，避免快速长回答在卡片上「一跳一大段」。
     */
    static final long MIN_FLUSH_DELTA_CHARS = 120;

    /**
     * Hard per-card operation spacing. Feishu allows at most 10 CardKit
     * operations/second for one card; 120ms leaves a little clock/network
     * jitter headroom while still letting phase transitions feel immediate.
     */
    static final long PLATFORM_MIN_INTERVAL_MS = 120;

    /**
     * Markdown element id baked into the initial streaming card.
     * Content-update calls reference this id. Public so tests can assert.
     */
    public static final String STREAM_ELEMENT_ID = "stream_md";

    /** Default text shown when the card is first created, before any delta arrives. */
    public static final String DEFAULT_INITIAL_TEXT = "🤔 思考中...";

    private final FeishuClientFactory clientFactory;
    private final ObjectMapper objectMapper;

    /** sessionKey → CardSession. sessionKey is an opaque UUID handed back to the caller. */
    private final ConcurrentHashMap<String, CardSession> activeSessions = new ConcurrentHashMap<>();

    /**
     * 把「平台最小间隔」的等待从消费线程挪走：force 太频繁时交给这个单线程
     * 调度器延后发送，避免 Token 流线程被 sleep 卡住。
     */
    private final java.util.concurrent.ScheduledExecutorService flushScheduler =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "feishu-card-flush");
                t.setDaemon(true);
                return t;
            });

    public FeishuStreamingCardManager(FeishuClientFactory clientFactory, ObjectMapper objectMapper) {
        this.clientFactory = clientFactory;
        this.objectMapper = objectMapper;
    }

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        flushScheduler.shutdownNow();
    }

    // ------------------------------------------------------------------
    // Session state
    // ------------------------------------------------------------------

    /** Terminal-state CAS guard — at most one of {finishCard, failCard} wins per session. */
    enum Status { STREAMING, FINISHED, FAILED }

    /** Result of the two independently fallible terminal CardKit operations. */
    public record FinishResult(boolean finalContentUpdated, boolean streamingClosed) {
        public boolean success() {
            return finalContentUpdated && streamingClosed;
        }
    }

    /**
     * One in-flight streaming card. State is mutated by a single Reactor
     * thread per session (the one consuming the {@code Flux}), so all
     * mutable fields are either {@code volatile} (visibility across the
     * eventual terminal call) or guarded by the session monitor.
     */
    static final class CardSession {
        final String sessionKey;
        final Long channelId;
        final String cardId;
        final String messageId;
        final StringBuilder accumulated = new StringBuilder();
        final AtomicInteger sequence = new AtomicInteger(0);
        final AtomicReference<Status> status = new AtomicReference<>(Status.STREAMING);
        /**
         * Time of the most recent flush. Initialised to a value well in
         * the past so the very first {@link #appendContent} always
         * flushes — the receiver sees the first token instantly instead
         * of waiting up to {@link #THROTTLE_INTERVAL_MS} for the second.
         */
        volatile long lastFlushMs = Long.MIN_VALUE / 2;

        /** 最后一次成功推送的快照；相同内容不再重复调用 CardKit。 */
        volatile String lastSentSnapshot;

        /** 上次成功推送后累计的新字符数；500ms 窗口内的提前刷新阈值判定用。 */
        int addedChars;

        /** 已排队的延迟刷新；同一 session 至多一个。 */
        volatile java.util.concurrent.ScheduledFuture<?> pendingFlush;

        CardSession(String sessionKey, Long channelId, String cardId, String messageId) {
            this.sessionKey = sessionKey;
            this.channelId = channelId;
            this.cardId = cardId;
            this.messageId = messageId;
        }

        boolean isStreaming() {
            return status.get() == Status.STREAMING;
        }
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /**
     * Build the streaming card, push it as an interactive message, and
     * register an in-memory session.
     *
     * @param channelId      aiworker_channel row id — picks SDK client
     * @param receiveIdType  one of {@code open_id} / {@code chat_id} /
     *                       {@code email} / {@code union_id} /
     *                       {@code user_id}
     * @param receiveId      the chat or user id to receive the card
     * @param initialText    bubble text shown before the first delta;
     *                       null → {@link #DEFAULT_INITIAL_TEXT}
     * @return sessionKey for subsequent calls, or null on failure
     */
    public String createAndDeliver(Long channelId, String receiveIdType,
                                    String receiveId, String initialText) {
        return createAndDeliver(channelId, receiveIdType, receiveId, initialText, null);
    }

    public String createAndDeliver(Long channelId, String receiveIdType,
                                    String receiveId, String initialText, String replyToMessageId) {
        if (channelId == null || receiveIdType == null || receiveId == null) {
            log.warn("[feishu-stream] createAndDeliver missing required arg(s)");
            return null;
        }
        String firstText = (initialText == null || initialText.isBlank())
                ? DEFAULT_INITIAL_TEXT
                : initialText;
        try {
            Client client = clientFactory.client(channelId);

            String cardId = sdkCreateCard(client, firstText);
            if (cardId == null) {
                return null;
            }
            String messageId = null;
            if (replyToMessageId != null && !replyToMessageId.isBlank()) {
                try {
                    messageId = sdkReplyInteractiveMessage(client, cardId, replyToMessageId);
                } catch (Exception e) {
                    log.warn("[feishu-stream] Quoted card delivery failed; falling back to normal delivery: {}",
                            e.getMessage());
                }
            }
            if (messageId == null) {
                messageId = sdkSendInteractiveMessage(client, receiveIdType, receiveId, cardId);
            }
            if (messageId == null) {
                // Card built but couldn't deliver — best effort close so the
                // server-side card isn't orphaned in streaming mode forever.
                tryCloseStreamingSilently(client, cardId);
                return null;
            }
            String sessionKey = UUID.randomUUID().toString();
            CardSession session = new CardSession(sessionKey, channelId, cardId, messageId);
            activeSessions.put(sessionKey, session);
            log.info("[feishu-stream] Card created: sessionKey={}, cardId={}, messageId={}",
                    sessionKey, abbrev(cardId), abbrev(messageId));
            return sessionKey;
        } catch (Exception e) {
            log.error("[feishu-stream] createAndDeliver failed: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * Append delta text to the running session. A forced update bypasses the
     * normal 500ms UX throttle but still respects the platform hard limit.
     *
     * <p>No-op when {@code sessionKey} is unknown or the session has
     * already reached a terminal status — keeps the caller's
     * {@code doOnNext} loop simple ("just push every chunk").
     */
    public void appendContent(String sessionKey, String contentDelta, boolean forceFlush) {
        CardSession session = activeSessions.get(sessionKey);
        if (session == null || !session.isStreaming()) {
            return;
        }
        if (contentDelta != null && !contentDelta.isEmpty()) {
            synchronized (session) {
                session.accumulated.append(contentDelta);
                session.addedChars += contentDelta.length();
            }
        }
        flushWithPolicy(session, forceFlush);
    }

    /**
     * Replace the streaming element with a full progress snapshot.
     *
     * <p>CardKit's content API expects the complete current text on every
     * update. Agent progress is not append-only ("thinking" becomes "calling
     * a tool", then "replying"), so treating snapshots as deltas duplicates
     * the entire trace on every refresh.
     */
    public boolean updateContent(String sessionKey, String fullContent, boolean forceFlush) {
        CardSession session = activeSessions.get(sessionKey);
        if (session == null || !session.isStreaming()) return false;
        replaceAccumulated(session, fullContent != null ? fullContent : "");
        return flushWithPolicy(session, forceFlush);
    }

    /**
     * Push final content and turn off streaming mode. Idempotent —
     * a second call is a no-op. After return, the sessionKey is no
     * longer known to the manager.
     */
    public FinishResult finishCard(String sessionKey, String finalContent) {
        CardSession session = activeSessions.get(sessionKey);
        if (session == null) return new FinishResult(false, false);
        if (!session.status.compareAndSet(Status.STREAMING, Status.FINISHED)) {
            return new FinishResult(false, false);
        }
        boolean contentUpdated = false;
        boolean streamingClosed = false;
        try {
            cancelPendingFlush(session);
            replaceAccumulated(session, finalContent != null ? finalContent : "");
            contentUpdated = flushWithRetry(session);
            streamingClosed = closeStreamingWithRetry(session, summaryFor(finalContent));
            return new FinishResult(contentUpdated, streamingClosed);
        } finally {
            activeSessions.remove(sessionKey);
            log.info("[feishu-stream] Card finished: sessionKey={}, contentLen={}, contentUpdated={}, closed={}",
                    sessionKey, finalContent == null ? 0 : finalContent.length(),
                    contentUpdated, streamingClosed);
        }
    }

    /**
     * Mark the session failed. The current accumulator gets an error
     * suffix; the card is closed so the typing animation stops.
     * Idempotent.
     */
    public FinishResult failCard(String sessionKey, String errorMessage) {
        CardSession session = activeSessions.get(sessionKey);
        if (session == null) return new FinishResult(false, false);
        if (!session.status.compareAndSet(Status.STREAMING, Status.FAILED)) {
            return new FinishResult(false, false);
        }
        boolean contentUpdated = false;
        boolean streamingClosed = false;
        try {
            cancelPendingFlush(session);
            String tail;
            synchronized (session) {
                if (session.accumulated.length() == 0) {
                    tail = "⚠️ 处理失败：" + safe(errorMessage);
                } else {
                    tail = session.accumulated + "\n\n⚠️ " + safe(errorMessage);
                }
                session.accumulated.setLength(0);
                session.accumulated.append(tail);
            }
            contentUpdated = flushWithRetry(session);
            streamingClosed = closeStreamingWithRetry(session, "⚠️ 处理失败");
            return new FinishResult(contentUpdated, streamingClosed);
        } finally {
            activeSessions.remove(sessionKey);
            log.warn("[feishu-stream] Card failed: sessionKey={}, contentUpdated={}, closed={}, error={}",
                    sessionKey, contentUpdated, streamingClosed, errorMessage);
        }
    }

    // ------------------------------------------------------------------
    // Inspection helpers (tests / metrics)
    // ------------------------------------------------------------------

    /** Visible for tests / metrics — number of in-flight sessions. */
    public int activeSessionCount() {
        return activeSessions.size();
    }

    /** Visible for tests — direct session lookup. */
    CardSession sessionFor(String sessionKey) {
        return activeSessions.get(sessionKey);
    }

    // ------------------------------------------------------------------
    // Internal — flush + SDK seams
    // ------------------------------------------------------------------

    private boolean flushWithPolicy(CardSession session, boolean forceFlush) {
        String snapshot;
        int added;
        synchronized (session) {
            snapshot = session.accumulated.toString();
            added = session.addedChars;
        }
        // 内容没变（重复快照 / 空追加）→ 直接合并掉这次更新，不占平台配额。
        if (snapshot.equals(session.lastSentSnapshot)) {
            return true;
        }
        long now = currentTimeMs();
        long elapsed = now - session.lastFlushMs;
        if (!forceFlush) {
            if (elapsed < THROTTLE_INTERVAL_MS && added < MIN_FLUSH_DELTA_CHARS) {
                return true; // 最新快照仍在 accumulated 里，等窗口或阈值
            }
        } else if (elapsed < PLATFORM_MIN_INTERVAL_MS) {
            // 不再阻塞消费线程：延后到平台最小间隔结束再推。
            scheduleFlush(session, PLATFORM_MIN_INTERVAL_MS - elapsed);
            return true;
        }
        return flushSnapshot(session, snapshot, now);
    }

    /** 调度一次延迟刷新；同一 session 已有排队任务则不重复排队。 */
    private void scheduleFlush(CardSession session, long delayMs) {
        java.util.concurrent.ScheduledFuture<?> pending = session.pendingFlush;
        if (pending != null && !pending.isDone()) {
            return;
        }
        session.pendingFlush = scheduleDelayed(() -> {
            if (!session.isStreaming()) {
                return;
            }
            String snapshot;
            synchronized (session) {
                snapshot = session.accumulated.toString();
            }
            if (snapshot.equals(session.lastSentSnapshot)) {
                return;
            }
            flushSnapshot(session, snapshot, currentTimeMs());
        }, Math.max(1, delayMs));
    }

    /** Test seam: 默认投递到单线程调度器；测试可覆写为同步执行。 */
    protected java.util.concurrent.ScheduledFuture<?> scheduleDelayed(Runnable task, long delayMs) {
        return flushScheduler.schedule(task, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private void cancelPendingFlush(CardSession session) {
        java.util.concurrent.ScheduledFuture<?> pending = session.pendingFlush;
        if (pending != null) {
            pending.cancel(false);
        }
        session.pendingFlush = null;
    }

    /** One retry is enough to cover a transient rate-limit/network blip. */
    private boolean flushWithRetry(CardSession session) {
        if (flushTerminal(session)) return true;
        return flushTerminal(session);
    }

    /**
     * 终态刷新：必须同步完成（结果要回传给调用方决定是否降级发文本），
     * 所以这里仍会在需要时短暂等待平台最小间隔 —— 每个流最多发生一次。
     */
    private boolean flushTerminal(CardSession session) {
        String snapshot;
        synchronized (session) {
            snapshot = session.accumulated.toString();
        }
        if (snapshot.equals(session.lastSentSnapshot)) {
            return true;
        }
        long elapsed = currentTimeMs() - session.lastFlushMs;
        if (elapsed < PLATFORM_MIN_INTERVAL_MS
                && !pauseBeforeFlush(PLATFORM_MIN_INTERVAL_MS - elapsed)) {
            return false;
        }
        return flushSnapshot(session, snapshot, currentTimeMs());
    }

    private boolean flushSnapshot(CardSession session, String snapshot, long now) {
        int seq = session.sequence.incrementAndGet();
        try {
            Client client = clientFactory.client(session.channelId);
            sdkPushElementContent(client, session.cardId, STREAM_ELEMENT_ID, snapshot, seq);
            synchronized (session) {
                session.lastSentSnapshot = snapshot;
                session.addedChars = 0;
            }
            return true;
        } catch (Exception e) {
            log.warn("[feishu-stream] flush failed: sessionKey={}, seq={}, err={}",
                    session.sessionKey, seq, e.getMessage());
            return false;
        } finally {
            // Failed requests count against platform rate limits too.
            session.lastFlushMs = now;
        }
    }

    private boolean closeStreamingWithRetry(CardSession session, String summary) {
        if (closeStreaming(session, summary)) return true;
        return closeStreaming(session, summary);
    }

    private boolean closeStreaming(CardSession session, String summary) {
        long elapsed = currentTimeMs() - session.lastFlushMs;
        if (elapsed < PLATFORM_MIN_INTERVAL_MS
                && !pauseBeforeFlush(PLATFORM_MIN_INTERVAL_MS - elapsed)) {
            return false;
        }
        int seq = session.sequence.incrementAndGet();
        try {
            Client client = clientFactory.client(session.channelId);
            sdkCloseStreamingMode(client, session.cardId, seq, summary);
            return true;
        } catch (Exception e) {
            log.warn("[feishu-stream] closeStreaming failed: sessionKey={}, err={}",
                    session.sessionKey, e.getMessage());
            return false;
        } finally {
            session.lastFlushMs = currentTimeMs();
        }
    }

    private void tryCloseStreamingSilently(Client client, String cardId) {
        try {
            sdkCloseStreamingMode(client, cardId, 1, "⚠️ 卡片发送失败");
        } catch (Exception ignore) {
            // best-effort — already in an error path
        }
    }

    private void replaceAccumulated(CardSession session, String content) {
        synchronized (session) {
            session.accumulated.setLength(0);
            session.accumulated.append(content);
            session.addedChars = content.length();
        }
    }

    private boolean pauseBeforeFlush(long millis) {
        if (millis <= 0) return true;
        try {
            sleepMillis(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Test seam for advancing a fake clock without real sleeping. */
    protected void sleepMillis(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }

    static String summaryFor(String content) {
        String preview = content == null ? "" : content
                .replaceAll("[`*_>#~-]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (preview.isEmpty()) return "✅ 已完成";
        return preview.length() <= 80 ? preview : preview.substring(0, 77) + "...";
    }

    // ------------------------------------------------------------------
    // SDK seams (overridable in tests)
    // ------------------------------------------------------------------

    /** Build a streaming-mode schema-2.0 card. Returns the new card_id or null. */
    protected String sdkCreateCard(Client client, String initialText) throws Exception {
        String cardJson = objectMapper.writeValueAsString(buildInitialCardJson(initialText));
        CreateCardReq req = CreateCardReq.newBuilder()
                .createCardReqBody(CreateCardReqBody.newBuilder()
                        .type("card_json")
                        .data(cardJson)
                        .build())
                .build();
        CreateCardResp resp = client.cardkit().v1().card().create(req);
        if (!resp.success() || resp.getData() == null) {
            log.warn("[feishu-stream] card.create failed: code={}, msg={}", resp.getCode(), resp.getMsg());
            return null;
        }
        return resp.getData().getCardId();
    }

    /** Reply with the freshly-built card as a quoted interactive message. */
    protected String sdkReplyInteractiveMessage(Client client, String cardId,
                                                  String replyToMessageId) throws Exception {
        Map<String, Object> content = Map.of(
                "type", "card",
                "data", Map.of("card_id", cardId)
        );
        ReplyMessageReq req = ReplyMessageReq.newBuilder()
                .messageId(replyToMessageId)
                .replyMessageReqBody(ReplyMessageReqBody.newBuilder()
                        .msgType("interactive")
                        .content(objectMapper.writeValueAsString(content))
                        .replyInThread(false)
                        .build())
                .build();
        ReplyMessageResp resp = client.im().v1().message().reply(req);
        if (!resp.success() || resp.getData() == null) {
            log.warn("[feishu-stream] Quoted interactive message failed: code={}, msg={}",
                    resp.getCode(), resp.getMsg());
            return null;
        }
        return resp.getData().getMessageId();
    }

    protected String sdkSendInteractiveMessage(Client client, String receiveIdType,
                                                String receiveId, String cardId) throws Exception {
        Map<String, Object> content = Map.of(
                "type", "card",
                "data", Map.of("card_id", cardId)
        );
        CreateMessageReq req = CreateMessageReq.newBuilder()
                .receiveIdType(receiveIdType)
                .createMessageReqBody(CreateMessageReqBody.newBuilder()
                        .receiveId(receiveId)
                        .msgType("interactive")
                        .content(objectMapper.writeValueAsString(content))
                        .build())
                .build();
        CreateMessageResp resp = client.im().v1().message().create(req);
        if (!resp.success() || resp.getData() == null) {
            log.warn("[feishu-stream] interactive message send failed: code={}, msg={}",
                    resp.getCode(), resp.getMsg());
            return null;
        }
        return resp.getData().getMessageId();
    }

    /** Push the latest accumulator snapshot to the streaming element. */
    protected void sdkPushElementContent(Client client, String cardId, String elementId,
                                          String content, int sequence) throws Exception {
        ContentCardElementReq req = ContentCardElementReq.newBuilder()
                .cardId(cardId)
                .elementId(elementId)
                .contentCardElementReqBody(ContentCardElementReqBody.newBuilder()
                        .content(content)
                        .uuid(UUID.randomUUID().toString())
                        .sequence(sequence)
                        .build())
                .build();
        ContentCardElementResp resp = client.cardkit().v1().cardElement().content(req);
        if (!resp.success()) {
            throw new IllegalStateException("cardElement.content failed: cardId=" + abbrev(cardId)
                    + ", seq=" + sequence + ", code=" + resp.getCode() + ", msg=" + resp.getMsg());
        }
    }

    /** Flip streaming_mode=false so the receiving UI stops the typing animation. */
    protected void sdkCloseStreamingMode(Client client, String cardId, int sequence,
                                          String summary) throws Exception {
        Map<String, Object> settings = Map.of(
                "config", Map.of(
                        "streaming_mode", false,
                        "summary", Map.of("content", summaryFor(summary)))
        );
        SettingsCardReq req = SettingsCardReq.newBuilder()
                .cardId(cardId)
                .settingsCardReqBody(SettingsCardReqBody.newBuilder()
                        .settings(objectMapper.writeValueAsString(settings))
                        .uuid(UUID.randomUUID().toString())
                        .sequence(sequence)
                        .build())
                .build();
        SettingsCardResp resp = client.cardkit().v1().card().settings(req);
        if (!resp.success()) {
            throw new IllegalStateException("card.settings failed: cardId=" + abbrev(cardId)
                    + ", code=" + resp.getCode() + ", msg=" + resp.getMsg());
        }
    }

    // ------------------------------------------------------------------
    // Test seams + tiny helpers
    // ------------------------------------------------------------------

    /** Overridable so tests can pin time without involving Clock + reflection. */
    protected long currentTimeMs() {
        return System.currentTimeMillis();
    }

    /** Visible for tests. The "schema 2.0 streaming card" baseline. */
    Map<String, Object> buildInitialCardJson(String initialText) {
        // LinkedHashMap → deterministic JSON order, easier to log-grep
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("streaming_mode", true);
        config.put("update_multi", true);

        Map<String, Object> element = new LinkedHashMap<>();
        element.put("tag", "markdown");
        element.put("element_id", STREAM_ELEMENT_ID);
        element.put("content", initialText);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("elements", List.of(element));

        Map<String, Object> card = new LinkedHashMap<>();
        card.put("schema", "2.0");
        card.put("config", config);
        card.put("body", body);
        return card;
    }

    private static String abbrev(String s) {
        if (s == null || s.length() <= 12) return s == null ? "" : s;
        return s.substring(0, 12) + "…";
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
