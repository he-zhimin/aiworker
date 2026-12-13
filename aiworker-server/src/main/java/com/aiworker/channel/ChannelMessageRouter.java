package com.aiworker.channel;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import com.aiworker.agent.AgentService;
import com.aiworker.agent.context.ChatOrigin;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.approval.ApprovalWorkflowService;
import com.aiworker.approval.ResolveOutcome;
import com.aiworker.config.StorageLocations;
import com.aiworker.approval.PendingApproval;
import com.aiworker.channel.event.ChannelMessageReceivedEvent;
import com.aiworker.channel.model.ChannelEntity;
import com.aiworker.channel.notification.ApprovalNotificationService;
import com.aiworker.channel.service.ChannelService;
import com.aiworker.channel.web.AgentStreamAccumulator;
import com.aiworker.channel.web.ChatStreamTracker;
import com.aiworker.exception.aiworkerException;
import com.aiworker.llm.model.ModelConfigEntity;
import com.aiworker.llm.service.ModelConfigService;
import com.aiworker.memory.event.ConversationCompletionPublisher;
import com.aiworker.tts.TtsService;
import com.aiworker.workspace.conversation.ConversationService;
import com.aiworker.workspace.conversation.model.ConversationEntity;
import com.aiworker.workspace.conversation.model.MessageContentPart;
import com.aiworker.workspace.core.service.ChatUploadLocationResolver;
import com.aiworker.workspace.conversation.model.MessageEntity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

/**
 * 渠道消息路由器
 * <p>
 * 采用每渠道独立队列架构：
 * - 每渠道一个 BlockingQueue，N 个消费线程从队列取消息处理
 * - 会话级「信箱」保证同一 conversationId 串行处理，但排队不再占用消费线程
 * - 同一会话并发到达时立即回执「前面还有 N 条」，避免用户以为消息丢了
 * - 500ms 防抖：同一会话的连续消息合并为一条
 * - Web 渠道不走队列（有自己的 SSE 流程）
 *
 * @author aiworker Team
 */
@Slf4j
@Component
public class ChannelMessageRouter {

    private final AgentService agentService;
    private final ConversationService conversationService;
    private final ChannelService channelService;
    private final ChannelSessionStore channelSessionStore;
    private final ApprovalWorkflowService approvalService;
    private final ApprovalNotificationService approvalNotificationService;
    private final ConversationCompletionPublisher completionPublisher;
    private final TtsService ttsService;
    private final ObjectMapper objectMapper;
    private final ChatStreamTracker streamTracker;
    private final ChannelChatOriginFactory chatOriginFactory;
    private final ChannelErrorClassifier errorClassifier;
    private final InboundMessageDeduplicator inboundDedup;
    /** Field-injected (rather than constructor) to avoid a signature
     *  change that would ripple through every test that constructs the
     *  router directly. Spring's stock publisher is always available. */
    @Autowired(required = false)
    private ApplicationEventPublisher events;

    /** Field-injected for the same reason as {@link #events}: the chat-upload
     *  resolver resolves the workspace-aware TTS output directory on the
     *  voice-reply path. Optional so tests that build the router directly
     *  still work; falls back to the legacy default dir when unset. */
    @Autowired(required = false)
    private com.aiworker.workspace.core.service.ChatUploadLocationResolver chatUploadLocationResolver;

    /** Field-injected for the same reason as {@link #events}: backs the
     *  /model magic command (list + switch). Optional so tests that build
     *  the router directly still work; when unset the command degrades to
     *  a "service unavailable" reply instead of failing message intake. */
    @Autowired(required = false)
    private ModelConfigService modelConfigService;

    /** Field-injected so the IM sync path can scrub hallucinated
     *  {@code /api/v1/files/generated/{id}} URLs (LLM wrote a UUID-shaped
     *  link without ever calling a render tool). The graph's FinalAnswerNode
     *  already does this, but the IM sync path accumulates {@code delta.content()}
     *  directly and bypasses FinalAnswerNode — without this scrub, the fake
     *  URL reaches the IM channel as a clickable link that 404s. */
    @Autowired(required = false)
    private com.aiworker.tool.document.GeneratedFileCache generatedFileCache;

    /** Session rotation for /new and idle auto-new-session. Field-injected
     *  for the same test-construction reason as {@link #events}: when unset
     *  (unit tests, stripped-down wiring) conversation ids are used verbatim,
     *  which is the legacy behaviour. */
    @Autowired(required = false)
    private ChannelConversationRotation conversationRotation;

    /** 队列条目：封装消息及其路由上下文；conversationId 在入队时已按代际解析，消费端不再重算 */
    private record QueueEntry(ChannelMessage message, ChannelAdapter adapter, ChannelEntity channelEntity,
                              String conversationId) {}

    /** 每个渠道类型的消息队列 */
    private final ConcurrentHashMap<String, LinkedBlockingQueue<QueueEntry>> channelQueues = new ConcurrentHashMap<>();

    /** 每个渠道类型的消费线程池 */
    private final ConcurrentHashMap<String, ExecutorService> channelExecutors = new ConcurrentHashMap<>();

    /** 会话级别的信箱：同一 conversationId 串行处理，排队消息不再占用消费线程 */
    private final ConcurrentHashMap<String, ConversationMailbox> mailboxes = new ConcurrentHashMap<>();

    /** 每个会话最近一次“排队回执”的发送时间，用于节流（避免连发刷屏） */
    private final ConcurrentHashMap<String, Long> lastBusyAckMs = new ConcurrentHashMap<>();

    /** 单会话信箱容量（不含正在处理的那条）：aiworker.channel.mailbox-capacity */
    @Value("${aiworker.channel.mailbox-capacity:20}")
    private int mailboxCapacity = 20;

    /** 排队回执最小间隔毫秒：aiworker.channel.busy-ack-min-interval-ms */
    @Value("${aiworker.channel.busy-ack-min-interval-ms:15000}")
    private long busyAckMinIntervalMs = 15_000L;

    /** 每个渠道的消费线程数：aiworker.channel.consumers-per-channel */
    @Value("${aiworker.channel.consumers-per-channel:4}")
    private int consumersPerChannel = 4;

    /** 每个渠道的队列容量：aiworker.channel.queue-capacity */
    @Value("${aiworker.channel.queue-capacity:1000}")
    private int queueCapacity = 1000;

    /** 全局同时执行的会话轮次上限：aiworker.channel.max-active-turns */
    @Value("${aiworker.channel.max-active-turns:32}")
    private int maxActiveTurns = 32;

    /** Lazily created so directly-constructed routers (unit tests) work without Spring. */
    private volatile Semaphore activeTurnPermits;

    /** 平台消息 ID → 会话 ID：引用回复时据此把消息接回原会话。 */
    private final QuoteIndex quoteIndex = new QuoteIndex(4096);

    /** 同步回复等待上限（秒）：aiworker.channel.sync-reply-timeout-secs */
    @Value("${aiworker.channel.sync-reply-timeout-secs:600}")
    private long syncReplyTimeoutSecs = 600;

    /** /model 列表最多展示行数：aiworker.channel.model-list-max-rows */
    @Value("${aiworker.channel.model-list-max-rows:20}")
    private int modelListMaxRows = 20;

    /** 防抖调度器 */
    private final ScheduledExecutorService debounceScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "channel-debounce-scheduler");
        t.setDaemon(true);
        return t;
    });

    /** 防抖缓冲区：conversationId -> 待合并消息 */
    private final ConcurrentHashMap<String, PendingMessage> pendingMessages = new ConcurrentHashMap<>();

    /** busy_policy 取值：排队（默认） */
    static final String BUSY_POLICY_QUEUE = "queue";
    /** 每条入队消息都回执位次（默认）。 */
    static final String ACK_MODE_PER_MESSAGE = "per-message";
    /** 同一会话按 busy-ack-min-interval 节流回执（兼容旧行为）。 */
    static final String ACK_MODE_THROTTLED = "throttled";
    /** busy_policy 取值：直接拒绝 */
    static final String BUSY_POLICY_REJECT = "reject";

    /** 防抖等待时间（毫秒）。Package-private for unit-test access. */
    static final long DEBOUNCE_MS = 500;

    /**
     * Extended debounce window for suspected paste-split scenarios. WeCom
     * (and other IM clients) silently split a single pasted long prompt
     * into 2-4 separate messages when it exceeds the per-frame limit
     * (~2000 chars). The fragments arrive 0.5-2s apart, which means the
     * default {@link #DEBOUNCE_MS} flushes the first fragment before the
     * second one arrives — the agent then sees a torn context, calls the
     * LLM on a partial prompt, and gets re-triggered when the next
     * fragment lands. When merged content exceeds
     * {@link #LONG_TEXT_THRESHOLD} we extend the window so the merger has
     * time to absorb the rest.
     * <p>
     * Package-private for unit-test access.
     */
    static final long LONG_DEBOUNCE_MS = 2500;

    /**
     * Content length (chars) above which we treat the message as a likely
     * paste-split fragment. 1500 sits below the typical ~2000-char IM
     * client split point while staying well above any normally-typed
     * message, so the long-debounce path doesn't penalize ordinary
     * chatting. A short typed "hello" still flushes in 500ms.
     * <p>
     * Package-private for unit-test access.
     */
    static final int LONG_TEXT_THRESHOLD = 1500;

    /**
     * Pick the debounce window: extend to {@link #LONG_DEBOUNCE_MS} when
     * either the new arrival or the accumulated merged buffer looks like
     * a paste-split fragment, otherwise stay at {@link #DEBOUNCE_MS}.
     * <p>
     * Package-private + static so tests can pin the threshold without
     * spinning up the whole router (which has 12+ injected dependencies).
     */
    static long pickDebounceMs(int currentMergedLength) {
        return currentMergedLength > LONG_TEXT_THRESHOLD ? LONG_DEBOUNCE_MS : DEBOUNCE_MS;
    }

    /** 是否已关闭 */
    private volatile boolean shutdown = false;

    public ChannelMessageRouter(AgentService agentService,
                                ConversationService conversationService,
                                ChannelService channelService,
                                ChannelSessionStore channelSessionStore,
                                ApprovalWorkflowService approvalService,
                                ApprovalNotificationService approvalNotificationService,
                                ConversationCompletionPublisher completionPublisher,
                                TtsService ttsService,
                                ObjectMapper objectMapper,
                                ChatStreamTracker streamTracker,
                                ChannelChatOriginFactory chatOriginFactory,
                                ChannelErrorClassifier errorClassifier,
                                InboundMessageDeduplicator inboundDedup) {
        this.agentService = agentService;
        this.conversationService = conversationService;
        this.channelService = channelService;
        this.channelSessionStore = channelSessionStore;
        this.approvalService = approvalService;
        this.approvalNotificationService = approvalNotificationService;
        this.completionPublisher = completionPublisher;
        this.ttsService = ttsService;
        this.objectMapper = objectMapper;
        this.streamTracker = streamTracker;
        this.chatOriginFactory = chatOriginFactory;
        this.errorClassifier = errorClassifier;
        this.inboundDedup = inboundDedup;
    }

    // ==================== 防抖辅助类 ====================

    /**
     * 防抖待合并消息
     */
    private static class PendingMessage {
        final ChannelAdapter adapter;
        final ChannelEntity channelEntity;
        final ChannelMessage firstMessage;
        final StringBuilder mergedContent;
        volatile ScheduledFuture<?> timer;

        PendingMessage(ChannelMessage message, ChannelAdapter adapter, ChannelEntity channelEntity) {
            this.firstMessage = message;
            this.adapter = adapter;
            this.channelEntity = channelEntity;
            this.mergedContent = new StringBuilder(message.getContent() != null ? message.getContent() : "");
        }

        synchronized void appendContent(String content) {
            if (content != null && !content.isBlank()) {
                if (!mergedContent.isEmpty()) {
                    mergedContent.append('\n');
                }
                mergedContent.append(content);
            }
        }

        synchronized String getMergedContent() {
            return mergedContent.toString();
        }
    }

    // ==================== 会话信箱 ====================

    /** submit 返回值：会话空闲，调用线程应立即执行该任务。 */
    static final int MAILBOX_START_NOW = 0;
    /** submit 返回值：排队已满，任务未入队。 */
    static final int MAILBOX_FULL = -1;
    /** submit 返回值：会话繁忙且 busy_policy=reject，任务未入队。 */
    static final int MAILBOX_REJECTED = -2;

    /**
     * 单会话串行信箱。
     * <p>
     * 同一会话同时只有一个任务在执行，后续任务按 FIFO 排队；排队的消息
     * 由当前执行线程在收尾时顺带取出继续处理，因此等待中的会话不会占住
     * 渠道消费线程（4 个消费线程不会被同一个会话的积压耗尽）。
     * <p>
     * submit 返回“前面还有几条”（含正在处理的那一条），供路由器立即回执；
     * 返回 {@link #MAILBOX_START_NOW} 表示空闲、由调用线程执行。
     * <p>
     * 信箱对象不随空闲回收——与原先的会话锁一致，避免回收与并发 submit
     * 之间的竞态；会话数量级与活跃聊天数相当。
     */
    static final class ConversationMailbox {
        private final ArrayDeque<Runnable> queued = new ArrayDeque<>();
        private final int capacity;
        private boolean running;
        private boolean closed;

        ConversationMailbox(int capacity) {
            this.capacity = capacity;
        }

        /**
         * @param allowQueue false 时繁忙直接拒绝（busy_policy=reject）
         * @return {@link #MAILBOX_START_NOW}；正数 = 前面还有几条；
         *         {@link #MAILBOX_FULL} 或 {@link #MAILBOX_REJECTED}
         */
        synchronized int submit(Runnable task, boolean allowQueue) {
            if (closed) {
                return MAILBOX_REJECTED;
            }
            if (!running) {
                running = true;
                return MAILBOX_START_NOW;
            }
            if (!allowQueue) {
                return MAILBOX_REJECTED;
            }
            if (queued.size() >= capacity) {
                return MAILBOX_FULL;
            }
            queued.addLast(task);
            // 当前正在执行 1 条，加上刚入队的就是“前面还有几条”。
            return queued.size();
        }

        /** 取下一个待执行任务；返回 null 表示信箱已空（同时标记空闲）。 */
        synchronized Runnable next() {
            Runnable task = queued.pollFirst();
            if (task == null) {
                running = false;
            }
            return task;
        }

        /** 当前积压（含正在执行的那一条）；0 = 空闲。 */
        synchronized int depth() {
            return running ? queued.size() + 1 : 0;
        }

        synchronized void close() {
            closed = true;
            queued.clear();
        }
    }

    /**
     * Bounded LRU mapping platform message id → conversation id.
     * <p>Feishu (and other IM channels) expose only the quoted message's id;
     * this index lets a "quote + @bot" reply resume the conversation that owns
     * the quoted message instead of the currently active one. Bounded so a
     * long-running process cannot grow memory without limit.
     */
    static final class QuoteIndex {
        private final int capacity;
        private final Map<String, String> map;

        QuoteIndex(int capacity) {
            this.capacity = capacity;
            this.map = new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > QuoteIndex.this.capacity;
                }
            };
        }

        synchronized void put(String messageId, String conversationId) {
            if (messageId != null && !messageId.isBlank()
                    && conversationId != null && !conversationId.isBlank()) {
                map.put(messageId, conversationId);
            }
        }

        synchronized String get(String messageId) {
            return messageId == null ? null : map.get(messageId);
        }

        synchronized int size() {
            return map.size();
        }

        synchronized void clear() {
            map.clear();
        }
    }

    // ==================== 入队（替代原 route 方法） ====================

    /**
     * 将渠道消息入队到对应渠道的处理队列（防抖后入队）。
     * <p>
     * Webhook 调用此方法后立即返回，不阻塞。
     *
     * @param message       入站消息
     * @param adapter       来源渠道适配器（用于回复）
     * @param channelEntity 渠道配置（含关联 agentId）
     */
    public void enqueue(ChannelMessage message, ChannelAdapter adapter, ChannelEntity channelEntity) {
        // The adapter caches the ChannelEntity it was constructed with, so a
        // long-lived adapter (e.g. Feishu WS) keeps handing us a snapshot
        // that may be stale by the time the message arrives. Refresh from
        // the DB so a freshly-rebound agent (or any other routing-metadata
        // change applied without a restart) is honoured immediately.
        ChannelEntity fresh = freshChannelEntity(channelEntity);
        if (fresh == null) {
            // Channel deleted between adapter start and message arrival.
            // Skip everything — even the trigger publish, since the channel
            // no longer exists for downstream consumers to reference.
            return;
        }
        // Only drop on an EXPLICIT enabled=false. A null enabled (which the
        // production DB never returns but tests / hand-constructed entities
        // do) means "not declared", and treating it as disabled would
        // collapse every downstream behaviour into a silent drop — which is
        // exactly how the previous !Boolean.TRUE.equals(...) form regressed
        // mock-driven tests that don't bother seeding the flag.
        if (Boolean.FALSE.equals(fresh.getEnabled())) {
            log.warn("[{}] Channel {} (id={}) is disabled; dropping message from {}",
                    adapter.getChannelType(), fresh.getName(), fresh.getId(), message.getSenderId());
            return;
        }
        channelEntity = fresh;

        // Inbound idempotency, before ANY side effect (magic commands, trigger
        // fan-out, agent turn). IM platforms redeliver a message whose ack was
        // late, lost, or non-200; without this claim every redelivery runs its
        // own agent turn and the user gets the same answer again. Claiming here
        // rather than in each adapter means every channel — including the four
        // that never had dedup — is covered by one code path.
        if (!inboundDedup.claim(channelEntity.getId(), inboundIdentity(message),
                isWebhookChannel(channelEntity))) {
            log.info("[{}] Duplicate inbound message (id={}) on channel {}; dropping",
                    adapter.getChannelType(), inboundIdentity(message), channelEntity.getId());
            return;
        }

        String baseConversationId = buildConversationId(message, channelEntity.getId());
        String activeConversationId = conversationRotation == null
                ? baseConversationId
                : conversationRotation.active(baseConversationId);
        if (handleMagicCommand(message, adapter, channelEntity, baseConversationId, activeConversationId)) {
            return;
        }

        // Fan out to the trigger pipeline FIRST — channel_message and
        // content_match triggers fire on every received message regardless
        // of whether the channel has an agent attached. If we returned
        // early on a missing agent below without publishing, the workflow
        // side would silently lose every channel-event that doesn't also
        // route to a chat agent.
        publishChannelEvent(message, adapter, channelEntity);

        Long agentId = channelEntity.getAgentId();
        if (agentId == null) {
            log.warn("Channel {} has no associated agent, ignoring message from {}",
                    channelEntity.getName(), message.getSenderId());
            return;
        }

        if (shutdown) {
            log.warn("Router is shutting down, rejecting message from {}", message.getSenderId());
            return;
        }

        // Only normal prompts reach this point (control commands returned above).
        // Resolution order: quoted reply → its original conversation; plain
        // @bot with wake_on_mention → fresh generation; otherwise idle-aware
        // rotation of the active conversation.
        String conversationId = resolveInboundConversation(message, channelEntity, baseConversationId);

        String channelType = adapter.getChannelType();

        log.info("[{}] Enqueuing message: sender={}, conversationId={}, agentId={}",
                channelType, message.getSenderId(), conversationId, agentId);

        // Debounce + adaptive merge: same conversation messages within the
        // (500ms / 2.5s) window get concatenated into one. Adaptive: when
        // the merged buffer crosses the LONG_TEXT_THRESHOLD we extend to
        // LONG_DEBOUNCE_MS so paste-split fragments arrive together
        // instead of triggering one agent call per piece.
        synchronized (pendingMessages) {
            PendingMessage existing = pendingMessages.get(conversationId);
            if (existing != null) {
                // Sender boundary in groups: when a different user sends to the
                // same group within the debounce window, merging would attribute
                // both fragments to whoever sent first — the LLM then loses the
                // ability to tell who asked what. Flush the existing buffer
                // immediately so each user's text rides its own pending window.
                // Reentrant on `pendingMessages`, so the inner flushPending's
                // synchronized block re-acquires safely on the same thread.
                String existingSender = existing.firstMessage.getSenderId();
                String incomingSender = message.getSenderId();
                boolean sameSender = isSameSender(existingSender, incomingSender);
                if (!sameSender) {
                    log.info("[{}] Sender boundary in conversation {}: flushing pending from sender={}, accepting new sender={}",
                            channelType, conversationId, existingSender, incomingSender);
                    if (existing.timer != null) {
                        existing.timer.cancel(false);
                    }
                    flushPending(conversationId);
                    // Fall through to create a fresh pending for the new sender.
                } else {
                    // Same sender — original paste-split / rapid-follow merge path.
                    if (existing.timer != null) {
                        existing.timer.cancel(false);
                    }
                    existing.appendContent(message.getContent());
                    int mergedLen = existing.getMergedContent().length();
                    long debounceMs = pickDebounceMs(mergedLen);
                    existing.timer = debounceScheduler.schedule(
                            () -> flushPending(conversationId), debounceMs, TimeUnit.MILLISECONDS);
                    if (debounceMs > DEBOUNCE_MS) {
                        log.info("[{}] Long-text merger active: conversationId={}, mergedLen={}, debounce={}ms (paste-split suspected)",
                                channelType, conversationId, mergedLen, debounceMs);
                    } else {
                        log.debug("[{}] Message merged with pending (debounce {}ms): conversationId={}",
                                channelType, debounceMs, conversationId);
                    }
                    return;
                }
            }

            // 首条消息（或 sender boundary 之后的新 sender），创建 PendingMessage 并设定防抖定时器
            PendingMessage pending = new PendingMessage(message, adapter, channelEntity);
            pendingMessages.put(conversationId, pending);
            int firstLen = message.getContent() != null ? message.getContent().length() : 0;
            long debounceMs = pickDebounceMs(firstLen);
            pending.timer = debounceScheduler.schedule(
                    () -> flushPending(conversationId), debounceMs, TimeUnit.MILLISECONDS);
            if (debounceMs > DEBOUNCE_MS) {
                log.info("[{}] Long-text merger armed on first message: conversationId={}, len={}, debounce={}ms",
                        channelType, conversationId, firstLen, debounceMs);
            }
        }
    }

    /**
     * Publish a {@link ChannelMessageReceivedEvent} so the trigger module's
     * bridge can fan the message out to channel_message + content_match
     * triggers. Best-effort — a publish failure must never block the
     * primary chat-routing path. {@code messageId} is used as the dedup
     * key downstream so repeated webhook deliveries can't double-fire
     * the same trigger.
     */
    private void publishChannelEvent(ChannelMessage message, ChannelAdapter adapter,
                                     ChannelEntity channelEntity) {
        if (events == null || message == null || adapter == null || channelEntity == null) return;
        try {
            long ws = channelEntity.getWorkspaceId() == null ? 0L : channelEntity.getWorkspaceId();
            String channelType = adapter.getChannelType();
            // Reuse the identity the inbound claim uses so both agree on what
            // "the same message" is. Unlike the claim — which the deduplicator
            // scopes by channel id — this key travels to the trigger pipeline
            // unscoped, so anything we derive ourselves keeps the channelType
            // prefix: two channels can otherwise produce the same
            // sender+timestamp pair inside one workspace.
            String platformId = message.getMessageId();
            String messageId = (platformId != null && !platformId.isBlank())
                    ? platformId
                    : channelType + ":" + (inboundIdentity(message) != null
                            ? inboundIdentity(message)
                            : message.getSenderId() + "@" + System.currentTimeMillis());
            events.publishEvent(new ChannelMessageReceivedEvent(
                    ws,
                    channelType,
                    messageId,
                    message.getSenderId(),
                    message.getSenderName(),
                    message.getChatId(),
                    message.getContent()));
        } catch (Exception e) {
            log.warn("[ChannelMessageRouter] event publish failed for sender {}: {}",
                    message.getSenderId(), e.getMessage());
        }
    }

    /**
     * The stable identity of an inbound message, used both for the inbound
     * dedup claim and as the trigger pipeline's dedup key.
     *
     * <p>Prefers the platform message id — every adapter that has one puts it
     * on {@link ChannelMessage#getMessageId()}, and a redelivery carries the
     * same value. Adapters whose stable token is not the raw message id (WeCom
     * uses its {@code context_token}) put that token there instead.
     *
     * <p>Falls back to {@code sender@timestamp} when there is no id but the
     * platform stamped the message — still stable across redeliveries of the
     * same payload. Returns {@code null} when neither exists: there is nothing
     * to tell a redelivery apart from a fresh message, so the caller must fail
     * open rather than guess.
     *
     * <p>Package-private for unit-test access.
     */
    static String inboundIdentity(ChannelMessage message) {
        if (message == null) {
            return null;
        }
        String messageId = message.getMessageId();
        if (messageId != null && !messageId.isBlank()) {
            return messageId;
        }
        if (message.getTimestamp() == null) {
            return null;
        }
        return message.getSenderId() + "@" + message.getTimestamp();
    }

    /**
     * Has this inbound message already been claimed? A peek, not a claim —
     * the authoritative claim happens once, in {@link #enqueue}.
     *
     * <p>For adapters to call before expensive inbound work (media download,
     * payload decryption) so a known redelivery costs nothing. Adapters reach
     * it through the router they already hold, which keeps the deduplicator
     * out of every adapter constructor.
     *
     * @param identity the same value the adapter will put on
     *                 {@link ChannelMessage#getMessageId()}
     */
    public boolean isDuplicateInbound(Long channelId, String identity) {
        return inboundDedup.contains(channelId, identity);
    }

    /**
     * 决定入站消息落到哪个会话。
     * <ol>
     *   <li>「引用 + @」且 quote_routing 开启：接回被引用消息所属会话；</li>
     *   <li>群聊纯 @（无引用）且 wake_on_mention 开启：轮代后立即用新会话；</li>
     *   <li>其余：按空闲阈值轮代（onInbound）。</li>
     * </ol>
     */
    private String resolveInboundConversation(ChannelMessage message, ChannelEntity channelEntity,
                                              String baseConversationId) {
        boolean group = message.getChatId() != null;
        String quoted = message.getReplyToMessageId();
        if (quoted != null && channelConfigBoolean(channelEntity, "quote_routing", true)) {
            String target = quoteIndex.get(quoted);
            if (target != null) {
                log.info("[{}] quote_route=hit: replyTo={} -> conversationId={}",
                        message.getChannelType(), quoted, target);
                return target;
            }
            log.info("[{}] quote_route=miss: replyTo={} falls back to active conversation",
                    message.getChannelType(), quoted);
        }

        if (conversationRotation == null) {
            return baseConversationId;
        }
        if (group && quoted == null && Boolean.TRUE.equals(message.getBotMentioned())
                && channelConfigBoolean(channelEntity, "wake_on_mention", false)) {
            String rotated = conversationRotation.rotate(baseConversationId);
            log.info("[{}] wake_on_mention: rotated to {}", message.getChannelType(), rotated);
            return rotated;
        }
        return conversationRotation.onInbound(baseConversationId);
    }

    /**
     * 防抖到期：将合并后的消息真正放入渠道队列
     */
    private void flushPending(String conversationId) {
        PendingMessage pending;
        synchronized (pendingMessages) {
            pending = pendingMessages.remove(conversationId);
        }
        if (pending == null) return;

        // 更新消息内容为合并后的文本
        pending.firstMessage.setContent(pending.getMergedContent());

        String channelType = pending.adapter.getChannelType();
        // Remember where this inbound message landed so a later "quote + @"
        // reply to it can resume the same conversation.
        quoteIndex.put(pending.firstMessage.getMessageId(), conversationId);
        LinkedBlockingQueue<QueueEntry> queue = channelQueues.computeIfAbsent(channelType, this::createChannelQueue);

        boolean offered = queue.offer(new QueueEntry(pending.firstMessage, pending.adapter,
                pending.channelEntity, conversationId));
        if (!offered) {
            log.error("[{}] Message queue full (capacity={}), dropping message from {}",
                    channelType, queueCapacity, pending.firstMessage.getSenderId());
            // Never handed off — give the claim back so the platform's own
            // retry can still get an answer. A turn that ran and *failed*
            // keeps its claim: the user already got the error reply, and a
            // retry would only produce a second one.
            inboundDedup.release(pending.channelEntity != null ? pending.channelEntity.getId() : null,
                    inboundIdentity(pending.firstMessage));
            try {
                String replyTarget = resolveReplyTarget(pending.firstMessage);
                sendReply(pending.adapter, pending.firstMessage, replyTarget, "系统繁忙，请稍后再试");
            } catch (Exception e) {
                log.error("[{}] Failed to send busy message: {}", channelType, e.getMessage());
            }
        } else {
            log.debug("[{}] Message flushed to queue: conversationId={}, queueSize={}",
                    channelType, conversationId, queue.size());
        }
    }

    // ==================== 消费线程 ====================

    /**
     * 为渠道类型创建队列并启动消费线程
     */
    private LinkedBlockingQueue<QueueEntry> createChannelQueue(String channelType) {
        LinkedBlockingQueue<QueueEntry> queue = new LinkedBlockingQueue<>(queueCapacity);

        ExecutorService executor = Executors.newFixedThreadPool(consumersPerChannel, new ThreadFactory() {
            private int counter = 0;
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "channel-consumer-" + channelType + "-" + (counter++));
                t.setDaemon(true);
                return t;
            }
        });

        for (int i = 0; i < consumersPerChannel; i++) {
            executor.execute(() -> consumeLoop(channelType, queue));
        }

        channelExecutors.put(channelType, executor);
        log.info("[{}] Created message queue (capacity={}) with {} consumer threads",
                channelType, queueCapacity, consumersPerChannel);
        return queue;
    }

    /**
     * 消费线程循环：从队列取消息，交给会话信箱串行处理。
     * <p>
     * 会话繁忙时立即回执“前面还有 N 条”后返回，不在此线程等待——排队
     * 由信箱持有、由正在执行的线程收尾时继续消化。
     */
    private void consumeLoop(String channelType, LinkedBlockingQueue<QueueEntry> queue) {
        log.info("[{}] Consumer thread started: {}", channelType, Thread.currentThread().getName());
        while (!shutdown) {
            try {
                QueueEntry entry = queue.poll(1, TimeUnit.SECONDS);
                if (entry == null) {
                    continue; // 超时，重新检查 shutdown 标志
                }
                dispatchToMailbox(entry);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                log.error("[{}] Unexpected error in consumer loop: {}", channelType, e.getMessage(), e);
            }
        }
        log.info("[{}] Consumer thread stopped: {}", channelType, Thread.currentThread().getName());
    }

    /**
     * 把一条已防抖合并的消息投递到会话信箱。
     * <ul>
     *   <li>会话空闲 → 当前线程直接执行，并在结束后顺带消化排队的消息；</li>
     *   <li>繁忙且 busy_policy=queue → 入队并回执“前面还有 N 条”；</li>
     *   <li>繁忙且 busy_policy=reject / 队列已满 → 不入队，回执繁忙提示并释放
     *       去重认领（让平台的自动重投还有机会拿到答复）。</li>
     * </ul>
     */
    private void dispatchToMailbox(QueueEntry entry) {
        // Rotation already happened at enqueue time; reuse that id so the
        // mailbox and the persisted conversation never disagree.
        String conversationId = entry.conversationId();
        ConversationMailbox mailbox = mailboxes.computeIfAbsent(
                conversationId, k -> new ConversationMailbox(mailboxCapacity));
        boolean allowQueue = !BUSY_POLICY_REJECT.equalsIgnoreCase(
                channelConfigString(entry.channelEntity(), "busy_policy", BUSY_POLICY_QUEUE));

        Runnable task = () -> processMessage(
                entry.message(), entry.adapter(), entry.channelEntity(), conversationId);
        int ahead = mailbox.submit(task, allowQueue);

        if (ahead == MAILBOX_FULL || ahead == MAILBOX_REJECTED) {
            log.warn("[{}] Conversation {} busy ({}); message from {} not queued (policy={}, limit={})",
                    entry.adapter().getChannelType(), conversationId,
                    ahead == MAILBOX_FULL ? "queue full" : "reject policy",
                    entry.message().getSenderId(),
                    allowQueue ? BUSY_POLICY_QUEUE : BUSY_POLICY_REJECT, mailboxCapacity);
            inboundDedup.release(entry.channelEntity() != null ? entry.channelEntity().getId() : null,
                    inboundIdentity(entry.message()));
            sendBusyNotice(entry, ahead == MAILBOX_FULL
                    ? "⏳ 当前会话排队已满（" + mailboxCapacity + " 条），本条未处理，请稍后重试或发送 /new 开启新会话。"
                    : "⏳ 当前会话正在处理上一条消息，请稍后重试，或发送 /new 立即开启新会话。");
            return;
        }

        // 每条入队消息都要让用户看到自己的位次：
        // - ack_mode=per-message（默认）：立即回执，不节流；
        // - ack_mode=throttled：保留旧的 15s 节流（高频连发时少打扰）。
        if (ahead > MAILBOX_START_NOW) {
            log.info("[{}] Conversation {} busy; message from {} queued at position {}",
                    entry.adapter().getChannelType(), conversationId,
                    entry.message().getSenderId(), ahead);
            String ackMode = channelConfigString(entry.channelEntity(), "ack_mode", ACK_MODE_PER_MESSAGE);
            if (ACK_MODE_THROTTLED.equalsIgnoreCase(ackMode)) {
                sendBusyAckThrottled(conversationId, entry, ahead);
            } else {
                sendBusyNotice(entry, "⏳ 已收到：前面还有 " + ahead
                        + " 条（含正在处理的 1 条），处理完立刻执行你这条；发送 /wake 可立即开新会话。");
            }
            return;
        }

        // 会话空闲：把 drain 交给虚拟线程，渠道消费线程立刻归还，
        // 长任务不会占死 4 个 consumer。全局用信号量限流，防止同时开
        // 太多 agent 轮次。
        startDrain(entry, conversationId, mailbox, task);
    }

    /** 每会话一个虚拟线程按序消化信箱；全局 permit 限制同时执行的轮次。 */
    private void startDrain(QueueEntry entry, String conversationId,
                            ConversationMailbox mailbox, Runnable first) {
        Thread.ofVirtual()
                .name("channel-turn-" + conversationId)
                .start(() -> drainMailbox(entry, conversationId, mailbox, first));
    }

    private void drainMailbox(QueueEntry entry, String conversationId,
                              ConversationMailbox mailbox, Runnable first) {
        Runnable current = first;
        while (current != null) {
            Semaphore permits = turnPermits();
            boolean acquired = false;
            try {
                permits.acquire();
                acquired = true;
                current.run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("[{}] Mailbox drain interrupted for {}; queued messages dropped",
                        entry.adapter().getChannelType(), conversationId);
                mailbox.close();
                return;
            } catch (Exception e) {
                // processMessage already reports its own failures; this is a
                // last-resort guard so one bad turn can't kill the drain loop.
                log.error("[{}] Mailbox task failed for {}: {}", entry.adapter().getChannelType(),
                        conversationId, e.getMessage(), e);
            } finally {
                if (acquired) {
                    permits.release();
                }
            }
            current = mailbox.next();
        }
    }

    private Semaphore turnPermits() {
        Semaphore permits = activeTurnPermits;
        if (permits == null) {
            synchronized (this) {
                if (activeTurnPermits == null) {
                    activeTurnPermits = new Semaphore(Math.max(1, maxActiveTurns), true);
                }
                permits = activeTurnPermits;
            }
        }
        return permits;
    }

    /**
     * 排队回执带节流：同一会话在一个间隔内只发一次，避免用户连发时刷屏；
     * 每次发送的内容都是当时的真实位次。
     */
    private void sendBusyAckThrottled(String conversationId, QueueEntry entry, int ahead) {
        long now = System.currentTimeMillis();
        boolean[] send = {false};
        lastBusyAckMs.compute(conversationId, (k, previous) -> {
            if (previous == null || now - previous >= busyAckMinIntervalMs) {
                send[0] = true;
                return now;
            }
            return previous;
        });
        if (!send[0]) {
            return;
        }
        sendBusyNotice(entry, "⏳ 已加入队列：前面还有 " + ahead
                + " 条消息（含正在处理的 1 条），将依次回复；发送 /new 可立即开启新会话。");
    }

    /** 会话信箱积压（含正在执行的那一条）；0 = 空闲 / 从未收到消息。 */
    private int mailboxDepth(String conversationId) {
        ConversationMailbox mailbox = mailboxes.get(conversationId);
        return mailbox == null ? 0 : mailbox.depth();
    }

    /** 回执类消息（排队位置 / 繁忙提示）— 与回复正文分开，发送失败不影响主流程。 */
    private void sendBusyNotice(QueueEntry entry, String text) {
        try {
            String replyTarget = resolveReplyTarget(entry.message());
            if (replyTarget != null) {
                sendReply(entry.adapter(), entry.message(), replyTarget, text);
            }
        } catch (Exception e) {
            log.warn("[{}] Failed to send busy notice: {}",
                    entry.adapter().getChannelType(), e.getMessage());
        }
    }

    // ==================== 审批命令识别 ====================

    private static final java.util.Set<String> APPROVE_COMMANDS = java.util.Set.of(
            "approve", "/approve", "批准", "/批准");
    private static final java.util.Set<String> DENY_COMMANDS = java.util.Set.of(
            "deny", "/deny", "拒绝", "/拒绝");
    /** 带 pendingId 的审批命令格式：/approve a1b2c3 */
    private static final java.util.regex.Pattern APPROVE_WITH_ID =
            java.util.regex.Pattern.compile("^/?(approve|批准)\\s+([a-f0-9]{6,16})$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern DENY_WITH_ID =
            java.util.regex.Pattern.compile("^/?(deny|拒绝)\\s+([a-f0-9]{6,16})$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    private boolean isApproveCommand(String text) {
        String t = text.toLowerCase().strip();
        return APPROVE_COMMANDS.contains(t) || APPROVE_WITH_ID.matcher(t).matches();
    }

    private boolean isDenyCommand(String text) {
        String t = text.toLowerCase().strip();
        return DENY_COMMANDS.contains(t) || DENY_WITH_ID.matcher(t).matches();
    }

    /**
     * 从审批命令中提取 shortId（如 "/approve a1b2c3" → "a1b2c3"），无 id 则返回 null
     */
    private String extractShortId(String text) {
        java.util.regex.Matcher m = APPROVE_WITH_ID.matcher(text.strip());
        if (m.matches()) return m.group(2);
        m = DENY_WITH_ID.matcher(text.strip());
        if (m.matches()) return m.group(2);
        return null;
    }

    /**
     * Identity gate shared by /approve and /deny (group-chat safety): only the
     * original human requester may resolve a pending. Agent/cron ("system") and
     * unattributed (null) approvals are fail-closed in IM — any group member
     * could otherwise approve OR deny/cancel a guarded action — and must be
     * handled from the admin console. Sends the rejection notice + logs and
     * returns {@code false} when the caller is not authorized.
     */
    private boolean approvalResolveAuthorized(PendingApproval pending, ChannelMessage message,
                                              ChannelAdapter adapter, String replyTarget) {
        String originalRequester = pending.getUserId();
        boolean systemOriginated = originalRequester == null || "system".equals(originalRequester);
        if (systemOriginated || !originalRequester.equals(message.getSenderId())) {
            sendReply(adapter, message, replyTarget, systemOriginated
                    ? "⚠️ 该审批由系统/定时任务发起，请在管理端处理。"
                    : "⚠️ 只有原始请求者可以审批此操作。");
            log.warn("[{}] Approval resolve rejected: sender={} != requester={} (systemOriginated={})",
                    adapter.getChannelType(), message.getSenderId(), originalRequester, systemOriginated);
            return false;
        }
        return true;
    }

    /**
     * When an /approve or /deny command carries an explicit short pendingId
     * (e.g. "/deny a1b2c3"), verify it matches the conversation's current
     * pending before resolving — otherwise a stale or copy-pasted id would
     * silently act on the wrong pending. Sends the mismatch notice and returns
     * {@code true} (caller must abort) when the ids don't line up.
     */
    private boolean pendingIdMismatch(String userText, PendingApproval pending,
                                      ChannelAdapter adapter, ChannelMessage message,
                                      String replyTarget) {
        String shortId = extractShortId(userText);
        if (shortId != null && !pending.getPendingId().startsWith(shortId)) {
            sendReply(adapter, message, replyTarget, "⚠️ 审批ID不匹配。当前待审批: "
                    + pending.getPendingId().substring(0, Math.min(6, pending.getPendingId().length())));
            return true;
        }
        return false;
    }

    // ==================== 消息处理（原 route 逻辑 + 审批拦截层） ====================

    /**
     * 处理单条消息：保存 -> 调用 Agent -> 保存回复 -> 发送回复
     * <p>
     * 当钉钉渠道启用 AI Card 时，走流式卡片路径。
     */
    /** 私聊判定与适配器侧一致：无 chatId，或 chatId 就是发送者本人。 */
    private static boolean isDirectMessage(ChannelMessage message) {
        String chatId = message.getChatId();
        return chatId == null || chatId.equals(message.getSenderId());
    }

    private void processMessage(ChannelMessage message, ChannelAdapter adapter,
                                ChannelEntity channelEntity, String conversationId) {
        // The snapshot captured at enqueue time can be stale: an admin may
        // have rebound, deleted, or disabled the channel between debounce-
        // queue and flush. Re-read here so the rest of this method sees the
        // current state, and fail closed on deletion / disable so we don't
        // process traffic for a channel the admin has shut down.
        ChannelEntity fresh = freshChannelEntity(channelEntity);
        if (fresh == null) {
            log.warn("[{}] Channel id={} not found at processing time; dropping message from {}",
                    adapter.getChannelType(),
                    channelEntity != null ? channelEntity.getId() : null,
                    message.getSenderId());
            return;
        }
        if (Boolean.FALSE.equals(fresh.getEnabled())) {
            log.warn("[{}] Channel {} (id={}) is disabled at processing time; dropping message from {}",
                    adapter.getChannelType(), fresh.getName(), fresh.getId(), message.getSenderId());
            return;
        }
        channelEntity = fresh;
        // 二级闸（防御纵深）：渠道声明"群聊必须 @ 机器人才唤醒"时，
        // 即使上游入口遗漏了适配器闸门，路由层仍会再拦一次。
        if (adapter.requiresBotMention(channelEntity)
                && !isDirectMessage(message)
                && !Boolean.TRUE.equals(message.getBotMentioned())) {
            log.warn("[{}] mention gate (router) DROP: conversationId={}, sender={}, botMentioned={}",
                    adapter.getChannelType(), conversationId, message.getSenderId(), message.getBotMentioned());
            return;
        }
        Long agentId = channelEntity.getAgentId();
        log.info("[{}] Processing message: sender={}, conversationId={}, agentId={}",
                adapter.getChannelType(), message.getSenderId(), conversationId, agentId);

        try {
            // Magic commands run before the agent-binding check so /help and
            // /status still answer on a channel with no agent attached.
            // Already enqueue-rotated: this id doubles as base (rotate strips ~N).
            if (handleMagicCommand(message, adapter, channelEntity, conversationId, conversationId)) {
                return;
            }
            if (agentId == null) {
                log.warn("[{}] Channel {} has no associated agent at processing time; dropping message from {}",
                        adapter.getChannelType(), channelEntity.getName(), message.getSenderId());
                return;
            }

            // ======= 审批拦截层 =======
            String userText = message.getContent() != null ? message.getContent().trim() : "";
            PendingApproval pending = approvalService.findPendingByConversation(conversationId);

            if (pending != null) {
                String replyTarget = resolveReplyTarget(message);

                if (isApproveCommand(userText)) {
                    // pendingId 校验：approve / deny 共用——命令带 shortId 时必须匹配当前 pending。
                    if (pendingIdMismatch(userText, pending, adapter, message, replyTarget)) {
                        return;
                    }
                    // 身份校验：approve / deny 共用同一道门禁（群聊安全 + system/null fail-closed）。
                    if (!approvalResolveAuthorized(pending, message, adapter, replyTarget)) {
                        return;
                    }
                    // Approve via IM: workflow.resolveAndConsume runs DB + metadata + memory atomically.
                    ResolveOutcome consumeOutcome = approvalService.resolveAndConsume(
                            pending.getPendingId(), message.getSenderId());
                    if (consumeOutcome.isAlreadyResolved()) {
                        sendReply(adapter, message, replyTarget, "⚠️ 审批记录已过期或已被处理。");
                        return;
                    }
                    PendingApproval consumed = consumeOutcome.consumedSnapshot();
                    log.info("[{}] Approval APPROVED via IM command: pendingId={}, tool={}, msgRewritten={}",
                            adapter.getChannelType(), consumed.getPendingId(), consumed.getToolName(),
                            consumeOutcome.messagesRewritten());

                    replayApprovedToolCall(consumed, conversationId, adapter, message, channelEntity);
                    return;

                } else if (isDenyCommand(userText)) {
                    // pendingId 校验：与 approve 一致——命令带 shortId 时必须匹配当前 pending，
                    // 否则 /deny <其它ID> 会错误地拒绝当前 conversation 的 pending。
                    if (pendingIdMismatch(userText, pending, adapter, message, replyTarget)) {
                        return;
                    }
                    // 身份校验：deny 与 approve 共用门禁。否则群里任意成员可拒绝/取消他人的
                    // pending，system/null 发起的审批也会被任意人 deny（取消审批、清 placeholder、
                    // 写入 denied 状态）；这类审批改到管理端处理。
                    if (!approvalResolveAuthorized(pending, message, adapter, replyTarget)) {
                        return;
                    }
                    // Deny via IM: workflow.resolve owns the full state-machine transition.
                    ResolveOutcome denyOutcome = approvalService.resolve(
                            pending.getPendingId(), message.getSenderId(), "denied");
                    if (denyOutcome.isAlreadyResolved()) {
                        sendReply(adapter, message, replyTarget, "⚠️ 审批记录已过期或已被处理。");
                        return;
                    }
                    conversationService.removeApprovalPlaceholders(conversationId);
                    String denyHint = "⛔ 已拒绝执行工具: " + pending.getToolName();
                    persistAndBroadcastApprovalHint(conversationId, denyHint,
                            "denied", pending.getPendingId(), pending.getToolName());
                    sendReply(adapter, message, replyTarget, denyHint);
                    log.info("[{}] Approval DENIED via IM command: pendingId={}, tool={}, msgRewritten={}",
                            adapter.getChannelType(), pending.getPendingId(), pending.getToolName(),
                            denyOutcome.messagesRewritten());
                    return;

                } else if (adapter.usesInteractiveApprovalCards()) {
                    // Channel approves via button-clicks on an interactive
                    // card, NOT via /approve text. A casual follow-up
                    // message from the user during the wait window MUST
                    // NOT auto-cancel the pending — the button click is
                    // the canonical decision path. Treat the new message
                    // as a fresh turn; the pending stays alive until the
                    // user clicks Approve / Deny, the GC TTL expires, or
                    // the workflow explicitly resolves it.
                    log.info("[{}] Non-approval message while pending exists; channel uses card buttons so NOT auto-cancelling pendingId={}",
                            adapter.getChannelType(), pending.getPendingId());
                    // Fall through to process the new message normally.
                } else {
                    // Non-approval message while a pending exists → treat as implicit deny.
                    // Text-command channels rely on this: the user is told
                    // "type /approve <id>" and anything else is an implicit
                    // change of mind.
                    approvalService.resolve(pending.getPendingId(), message.getSenderId(), "denied");
                    conversationService.removeApprovalPlaceholders(conversationId);
                    String cancelHint = "⛔ 审批已取消。将继续处理您的新消息。";
                    persistAndBroadcastApprovalHint(conversationId, cancelHint,
                            "cancelled", pending.getPendingId(), pending.getToolName());
                    sendReply(adapter, message, replyTarget, cancelHint);
                    log.info("[{}] Approval auto-cancelled (non-approval message): pendingId={}",
                            adapter.getChannelType(), pending.getPendingId());
                    // Fall through to process the new message normally.
                }
            }
            // ======= 审批拦截层结束 =======

            // Ensure the conversation exists, seeded with the agent's
            // currently-configured default model so per-conversation model
            // selection works for IM channels too (issue #183).
            //
            // Two-part behaviour, both inside getOrCreateSharedConversation:
            //   1. Brand-new conversation → write defaultModelName so the
            //      very first turn picks the right model; user can later
            //      switch via the admin UI (updateConversationModel) and the
            //      override sticks.
            //   2. Pre-existing conversation with model still null (legacy
            //      rows created before #183 fix) → backfill once, then leave
            //      alone. Already-pinned conversations are never overwritten.
            //
            // We pass provider=null because AgentEntity doesn't carry a
            // provider field — the downstream ProviderChatModelFactory
            // resolves provider from the model name. The seed logic in
            // ConversationService treats (null, name) as no-seed (both
            // fields must be non-blank to take effect), which is the
            // correct defensive behaviour: we only pin when we have a
            // complete (provider, model) pair from the admin UI.
            String agentDefaultModel = null;
            try {
                AgentEntity agentEntity = agentService.getAgent(agentId);
                agentDefaultModel = agentEntity.getModelName();
            } catch (Exception e) {
                // Agent deleted / disabled mid-flight — don't block message
                // intake. Downstream agentService.chatStructuredStream will
                // surface the real error to the user.
                log.debug("[{}] Could not load agent {} for model-seed lookup: {}",
                        adapter.getChannelType(), agentId, e.getMessage());
            }
            conversationService.getOrCreateSharedConversation(
                    conversationId, agentId, channelEntity.getWorkspaceId(),
                    null, agentDefaultModel);

            // 更新渠道会话存储（用于主动推送）
            String replyTarget = resolveReplyTarget(message);
            if (replyTarget != null) {
                channelSessionStore.saveOrUpdate(
                        conversationId,
                        adapter.getChannelType(),
                        replyTarget,
                        message.getSenderId(),
                        message.getSenderName(),
                        channelEntity.getId()
                );
            } else {
                log.warn("[{}] No reply target resolved for sender={}, skipping session store update",
                        adapter.getChannelType(), message.getSenderId());
            }

            // 保存用户消息（带 contentParts）
            // Group sender attribution: tag the persisted content + the
            // prompt with [@sender] in groups so the LLM can disambiguate
            // multiple users sharing one conversation. Single chats pass
            // through unchanged (chatId is null).
            List<MessageContentPart> parts = message.getContentParts();
            String attributedContent = applyGroupTag(message, message.getContent());
            MessageEntity savedUserMessage = conversationService.saveMessage(conversationId, "user", attributedContent,
                    withGroupTagInTextPart(message, parts));

            // 构建 prompt（语音输入时注入场景提示词）
            String promptText = buildPromptFromParts(message.getContent(), parts, message.getInputMode());
            // Re-apply the tag in case the prompt was assembled from
            // non-text parts (image/file) where buildPromptFromParts
            // ignored `content`. Idempotent: skips when already prefixed.
            promptText = applyGroupTag(message, promptText);

            // 注册到 ChatStreamTracker：让 graph 节点广播的事件（phase / content_delta / tool_call_* 等）
            // 能被 ChatConsole observer 订阅到。不注册 → broadcast() 会因 state==null 短路丢弃。
            // 同步 DB stream_status 让侧栏列表可以识别"该渠道对话正在运行"，从而触发 selectConversation 的 reconnect 分支。
            streamTracker.register(conversationId);
            streamTracker.incrementFlux(conversationId);
            conversationService.updateStreamStatus(conversationId, "running");
            // 捕获已保存 assistant 的 DB id，供 finally 的 done 事件带出来 —— 前端 useChat.done 处理器
            // 依赖 data.assistantMessageId 把本地流式 placeholder 的 client-uuid 升级为 DB id，这样
            // 紧接着 refreshCurrentConversationMessages 的 reconcile 能按 id 干净匹配，不会走"认领"兜底
            // 导致气泡丢失。
            Long savedAssistantId = null;
            try {
                // 流式路径：渠道实现了 StreamingChannelAdapter 则委托渠道渲染流式事件
                // RFC-063r §2.5: build the ChatOrigin once per channel-message
                // so cron jobs created during this conversation inherit the
                // channel binding (Issue #25 root path).
                ChatOrigin chatOrigin = chatOriginFactory.from(
                        channelEntity, message, conversationId, /* workspaceBasePath */ null)
                        .withUserMessageId(savedUserMessage != null ? savedUserMessage.getId() : null);

                if (adapter instanceof StreamingChannelAdapter streamingAdapter) {
                    savedAssistantId = processWithStreaming(message, streamingAdapter, conversationId, agentId, promptText, channelEntity, chatOrigin);
                } else {
                    // Sync path for non-streaming IM adapters (weixin / slack /
                    // discord / qq / telegram). We can't use agentService.chat()
                    // because its collector filters out `delta.isEvent()` deltas — that
                    // would silently drop the tool/plan events the Web Console
                    // mirror and the persisted execution metadata both need.
                    // Instead we consume chatStructuredStream directly through
                    // the shared accumulator (reply text, metadata, live mirror).
                    final String channelType = adapter.getChannelType();
                    // Channel-level toggle for relaying per-stage narration as
                    // standalone messages mid-run. Shares the key the streaming
                    // progress path uses so operators have one knob per channel.
                    // Disabled → narration is dropped from the IM channel (it is
                    // never part of the final reply either way; web observers
                    // still see it via the live broadcast).
                    final boolean relayNarration = channelConfigBoolean(
                            channelEntity, "stream_progress", true);
                    // Per-turn budget for progress narration. Some channels have a
                    // hard per-turn outbound quota (iLink WeChat: 10 messages per
                    // inbound, 11th+ → ret=-2 "prepare failed"). Narration is only
                    // a progress hint, so it must never consume the quota reserved
                    // for the final reply and attachments.
                    final int narrationBudget = adapter.maxNarrationMessagesPerTurn();
                    final java.util.concurrent.atomic.AtomicInteger narrationSent =
                            new java.util.concurrent.atomic.AtomicInteger();
                    // Shared accumulator: builds the segments/toolCalls metadata
                    // the Web console renders for history, mirrors events +
                    // deltas to live Web observers, and captures token usage +
                    // model attribution (_usage_final is consumed internally).
                    // Reply text also comes from it — same semantics as the
                    // legacy collector: persistOnly deltas included (DirectAnswerNode-
                    // routed answers arrive as persistOnly when CONTENT_STREAMED=true
                    // and IM channels still need the text for the outgoing reply),
                    // segmentOnly narration excluded (issue #120).
                    AgentStreamAccumulator accumulator = newAccumulator();
                    // Narration lifecycle: relayed messages on this path are
                    // permanent (IM messages cannot be retracted), so per-stage
                    // narration publishes one behind through the shared tracker —
                    // a pre-tool rehearsal (possibly a fabricated result table)
                    // is dropped once later content supersedes it instead of
                    // reaching the user verbatim.
                    final ProvisionalContentTracker narrationTracker =
                            new ProvisionalContentTracker(channelType);
                    agentService.chatStructuredStream(agentId, promptText, conversationId,
                                    message.getSenderId(), chatOrigin)
                            .doOnNext(delta -> {
                                accumulator.accept(delta, conversationId);
                                if (delta.isEvent()) {
                                    if ("tool_call_completed".equals(delta.eventType())) {
                                        narrationTracker.onToolObservation();
                                    }
                                    return;
                                }
                                if (delta.segmentOnly()) {
                                    // Per-stage narration ("Let me look that up…"), emitted as
                                    // one complete delta per agent loop iteration, each becoming
                                    // its own outgoing message so the user sees progress mid-run.
                                    String narration = delta.content() != null ? delta.content().trim() : "";
                                    if (relayNarration && !narration.isEmpty() && replyTarget != null) {
                                        if (narrationSent.get() >= narrationBudget) {
                                            log.debug("[{}] Narration relay budget exhausted ({}/{}), dropping",
                                                    channelType, narrationSent.get(), narrationBudget);
                                            return;
                                        }
                                        String publishable = narrationTracker.stageNarration(narration, delta.kind());
                                        if (publishable != null) {
                                            narrationSent.incrementAndGet();
                                            relayNarrationSafely(adapter, message, replyTarget, publishable);
                                        }
                                    }
                                }
                            })
                            .blockLast(Duration.ofSeconds(syncReplyTimeoutSecs));
                    String reply = accumulator.getContent();
                    // The last narration was held back until the answer was
                    // known: superseded → dropped, otherwise it still goes out
                    // (before the final reply) unless it duplicates it.
                    String heldNarration = narrationTracker.settle(!reply.isBlank());
                    if (heldNarration != null && replyTarget != null
                            && !heldNarration.equals(reply.trim())
                            && narrationSent.get() < narrationBudget) {
                        relayNarrationSafely(adapter, message, replyTarget, heldNarration);
                    }

                    // The IM sync path bypasses FinalAnswerNode, so hallucinated
                    // /api/v1/files/generated/{id} URLs (LLM wrote a fake link
                    // without calling a render tool) reach here verbatim. Scrub
                    // them to the user-visible warning so IM clients don't see
                    // a clickable link that 404s. Real tool-produced URLs are
                    // left intact for the channel adapter's scrubber to upgrade
                    // into native attachments.
                    if (generatedFileCache != null) {
                        String scrubbed = generatedFileCache.scrubMissingReferences(reply);
                        if (!scrubbed.equals(reply)) {
                            log.info("[{}] Scrubbed hallucinated generated-file URL(s) from IM reply ({} -> {} chars)",
                                    adapter.getChannelType(), reply.length(), scrubbed.length());
                            reply = scrubbed;
                        }
                    }

                    // 检查 chat 过程中是否产生了审批 pending
                    PendingApproval newPending = approvalService.findPendingByConversation(conversationId);
                    if (newPending != null) {
                        // Channel-specific approval rendering: WeCom overrides
                        // sendApprovalNotice to post a button_interaction card;
                        // every other adapter falls back to the markdown-text path
                        // on AbstractChannelAdapter (preserves PR-0 behavior for
                        // non-WeCom channels).
                        var notice = approvalNotificationService.buildNotice(newPending);
                        adapter.sendApprovalNotice(replyTarget, notice);
                        log.info("[{}] Approval triggered during chat, sent notice (NOT saved to DB): tool={}",
                                adapter.getChannelType(), newPending.getToolName());
                    } else {
                        // Tag error replies (matched by ChannelErrorClassifier — the
                        // "[错误]" content prefix / Bad request: / LLM error templates)
                        // with status='error' so BaseAgent.sanitizeForLlm drops them
                        // from the next turn's LLM history, breaking the self-replicating
                        // 400 loop. Only successful replies fire the ConversationCompletedEvent —
                        // error turns must not pollute memory extraction.
                        boolean isError = errorClassifier.isErrorReply(reply);
                        String status = isError ? "error" : "completed";
                        // Persist the full execution record (parts + metadata)
                        // so the Web console renders IM-routed turns exactly
                        // like Web direct chats. The content column keeps the
                        // scrubbed reply text that actually went out.
                        MessageEntity saved = conversationService.saveMessage(
                                conversationId, "assistant", reply,
                                accumulator.toAssistantParts(), status,
                                accumulator.getPromptTokens(), accumulator.getCompletionTokens(),
                                accumulator.getCacheReadTokens(), accumulator.getCacheWriteTokens(),
                                accumulator.getReasoningTokens(),
                                blankToNull(accumulator.getRuntimeModelName()),
                                blankToNull(accumulator.getRuntimeProviderId()),
                                accumulator.toMetadataJson());
                        savedAssistantId = saved != null ? saved.getId() : null;
                        if (!isError) {
                            publishConversationCompletedEvent(agentId, conversationId, message.getContent(), reply, chatOrigin);
                        }
                        renderReply(adapter, message, replyTarget, reply);
                        log.info("[{}] Reply sent to {}: {}chars",
                                adapter.getChannelType(), replyTarget, reply.length());

                        // 给 observer 推送完整的 assistant 消息以便前端一次性渲染为气泡
                        // （在 content_delta 事件可能没开的同步路径下作为兜底）
                        Map<String, Object> msgCompletePayload = new HashMap<>();
                        msgCompletePayload.put("conversationId", conversationId);
                        msgCompletePayload.put("content", reply);
                        if (savedAssistantId != null) {
                            msgCompletePayload.put("assistantMessageId", savedAssistantId);
                        }
                        msgCompletePayload.put("timestamp", System.currentTimeMillis());
                        streamTracker.broadcastObject(conversationId, "message_complete", msgCompletePayload);

                        // 语音回复：异步 TTS 合成并追加发送（先文本后语音，不阻塞）
                        maybeGenerateVoiceReply(message, adapter, replyTarget, conversationId, reply, channelEntity);

                        // Per-channel completion ack (e.g. Feishu ✅ reaction).
                        // No-op for adapters that haven't overridden the hook.
                        try {
                            adapter.onAgentCompleted(message);
                        } catch (Exception hookErr) {
                            log.debug("[{}] onAgentCompleted hook failed (non-fatal): {}",
                                    adapter.getChannelType(), hookErr.getMessage());
                        }
                    }
                }
            } finally {
                // 广播 done 事件让 observer 前端收尾（HashMap 允许 null 值缺失，Map.of 不允许）
                Map<String, Object> donePayload = new HashMap<>();
                donePayload.put("conversationId", conversationId);
                donePayload.put("status", "completed");
                if (savedAssistantId != null) {
                    donePayload.put("assistantMessageId", savedAssistantId);
                }
                donePayload.put("timestamp", System.currentTimeMillis());
                streamTracker.broadcastObject(conversationId, "done", donePayload);
                streamTracker.completeAndConsumeIfLast(conversationId);
                try {
                    conversationService.updateStreamStatus(conversationId, "idle");
                } catch (Exception e) {
                    log.debug("Failed to reset stream_status for {}: {}", conversationId, e.getMessage());
                }
            }

        } catch (Exception e) {
            log.error("[{}] Failed to process message from {}: {}",
                    adapter.getChannelType(), message.getSenderId(), e.getMessage(), e);

            // 尝试发送错误提示
            try {
                String errorTarget = resolveReplyTarget(message);
                sendReply(adapter, message, errorTarget, "抱歉，处理消息时出现错误：" + e.getMessage());
            } catch (Exception sendErr) {
                log.error("[{}] Failed to send error message: {}",
                        adapter.getChannelType(), sendErr.getMessage());
            }
        }
    }

    /**
     * Handle channel-native control commands before the message is persisted
     * or forwarded to the agent. A recognized command is terminal for this
     * inbound message: it never reaches the debounce queue or the LLM.
     */
    private boolean handleMagicCommand(ChannelMessage message, ChannelAdapter adapter,
                                       ChannelEntity channelEntity, String baseConversationId,
                                       String conversationId) {
        String userText = message != null ? message.getContent() : null;
        ChannelMagicCommand.Parsed command = ChannelMagicCommand.parse(userText).orElse(null);
        if (command == null) {
            return false;
        }
        String replyTarget = resolveReplyTarget(message);
        String reply = switch (command.type()) {
            case CLEAR -> {
                cancelPending(conversationId);
                conversationService.clearMessages(conversationId);
                yield ChannelMagicCommand.clearConfirmation();
            }
            case NEW -> {
                // Rotate to a fresh conversation id; the previous conversation
                // row is left untouched, so it stays viewable in the Web history
                // and long-term memory (PROFILE.md / MEMORY.md) still applies.
                // Queued messages in the old session keep draining there —
                // /new is an escape hatch, not a cancel.
                int queuedInOldSession = Math.max(0, mailboxDepth(conversationId) - 1);
                String rotated = conversationRotation == null
                        ? null
                        : conversationRotation.rotate(baseConversationId);
                if (rotated != null) {
                    cancelPending(conversationId);
                    startFreshConversation(rotated, conversationId, message, adapter, channelEntity);
                } else {
                    // No rotation service wired (direct construction in tests):
                    // keep the legacy in-place clear so /new still resets context.
                    cancelPending(conversationId);
                    conversationService.clearMessages(conversationId);
                }
                yield rotated != null
                        ? ChannelMagicCommand.newConfirmation(queuedInOldSession)
                        : "✨ 已开启新会话，之前的上下文不会带入。";
            }
            case WAKE -> {
                // Rotate to a fresh generation and run the trailing text there
                // immediately. The old session keeps draining untouched.
                String wakeText = command.args() == null ? "" : command.args().trim();
                int queuedInOldSession = Math.max(0, mailboxDepth(conversationId) - 1);
                String rotated = conversationRotation == null
                        ? null
                        : conversationRotation.rotate(baseConversationId);
                String targetConversation;
                if (rotated != null) {
                    cancelPending(conversationId);
                    startFreshConversation(rotated, conversationId, message, adapter, channelEntity);
                    quoteIndex.put(message.getMessageId(), rotated);
                    targetConversation = rotated;
                } else {
                    cancelPending(conversationId);
                    conversationService.clearMessages(conversationId);
                    targetConversation = conversationId;
                }
                String confirmation = wakeText.isEmpty()
                        ? ChannelMagicCommand.newConfirmation(queuedInOldSession)
                        : ChannelMagicCommand.wakeConfirmation(
                                ChannelConversationRotation.generationOf(targetConversation),
                                queuedInOldSession);
                if (replyTarget != null) {
                    renderReply(adapter, message, replyTarget, confirmation);
                }
                if (!wakeText.isEmpty()) {
                    enqueueWakeText(message, adapter, channelEntity, targetConversation, wakeText);
                }
                // Confirmation already sent above; keep ordering deterministic.
                yield null;
            }
            case STOP -> {
                cancelPending(conversationId);
                boolean stopped = streamTracker.requestStop(conversationId);
                yield stopped ? ChannelMagicCommand.stopConfirmation()
                        : ChannelMagicCommand.stopNothingRunning();
            }
            case HELP -> ChannelMagicCommand.helpText();
            case STATUS -> buildStatusReply(channelEntity, conversationId);
            case MODEL -> handleModelCommand(channelEntity, conversationId, command.args());
        };
        if (replyTarget != null && reply != null) {
            // renderAndSend (not sendMessage) so adapters that pre-post a
            // "thinking..." placeholder on inbound (WeCom reply_stream)
            // consume it here: the confirmation overwrites the placeholder
            // bubble in place and the keepalive refresher is stopped.
            // Plain sendMessage would leave the placeholder dangling forever.
            renderReply(adapter, message, replyTarget, reply);
        }
        log.info("[{}] Magic command handled: {} conversationId={}, sender={}",
                adapter.getChannelType(), command.type(), conversationId,
                message != null ? message.getSenderId() : null);
        return true;
    }

    /**
     * Materialise the new conversation a /new rotation points at and rebind the
     * proactive-push session to it, so /status and push agree before the next
     * message arrives. Failures never block the confirmation reply.
     */
    private void startFreshConversation(String newConversationId, String previousConversationId,
                                        ChannelMessage message, ChannelAdapter adapter,
                                        ChannelEntity channelEntity) {
        Long agentId = channelEntity.getAgentId();
        if (agentId != null) {
            try {
                // Carry the session-level model pin across the rotation: /new
                // resets context, not the user's model choice.
                String[] pinned = findPinnedModel(previousConversationId);
                conversationService.getOrCreateSharedConversation(newConversationId, agentId,
                        channelEntity.getWorkspaceId(),
                        pinned != null ? pinned[0] : null,
                        pinned != null ? pinned[1] : null);
            } catch (Exception e) {
                log.warn("[{}] Failed to pre-create conversation {}: {}",
                        adapter.getChannelType(), newConversationId, e.getMessage());
            }
        }
        String replyTarget = resolveReplyTarget(message);
        if (replyTarget == null) {
            return;
        }
        try {
            channelSessionStore.saveOrUpdate(newConversationId,
                    adapter.getChannelType(), replyTarget,
                    message.getSenderId(), message.getSenderName(), channelEntity.getId());
        } catch (Exception e) {
            log.warn("[{}] Failed to rebind session store to {}: {}",
                    adapter.getChannelType(), newConversationId, e.getMessage());
        }
    }

    /**
     * /wake 的执行体：把命令后的文本包装成一条正常消息，直接投递到目标会话，
     * 跳过防抖与去重（这条消息从未经过平台，去重认领属于 /wake 命令本身）。
     */
    private void enqueueWakeText(ChannelMessage original, ChannelAdapter adapter,
                                 ChannelEntity channelEntity, String conversationId, String text) {
        ChannelMessage wake = ChannelMessage.builder()
                .messageId(original.getMessageId() + ":wake")
                .channelType(original.getChannelType())
                .senderId(original.getSenderId())
                .senderName(original.getSenderName())
                .chatId(original.getChatId())
                .content(text)
                .contentType("text")
                .contentParts(List.of(MessageContentPart.text(text)))
                .inputMode(original.getInputMode())
                .timestamp(LocalDateTime.now())
                .replyToken(original.getReplyToken())
                .rawPayload(original.getRawPayload())
                .botMentioned(Boolean.TRUE)
                .build();
        dispatchToMailbox(new QueueEntry(wake, adapter, channelEntity, conversationId));
    }

    /** Build the /status reply; every lookup degrades gracefully to keep the command side-effect free. */
    private String buildStatusReply(ChannelEntity channelEntity, String conversationId) {
        StringBuilder sb = new StringBuilder("📊 会话状态\n");
        sb.append("- 会话: ").append(conversationId).append('\n');
        int generation = ChannelConversationRotation.generationOf(conversationId);
        sb.append("- 代际: ").append(generation == 0 ? "初始" : "第 " + generation + " 次轮换").append('\n');
        int ahead = Math.max(0, mailboxDepth(conversationId) - 1);
        sb.append("- 排队: ").append(ahead).append(" 条待执行（发送 /wake <文本> 可立即开新会话）").append('\n');
        Long agentId = channelEntity != null ? channelEntity.getAgentId() : null;
        String[] pinned = findPinnedModel(conversationId);
        if (agentId == null) {
            sb.append("- 智能体: 未绑定\n");
        } else {
            try {
                AgentEntity agent = agentService.getAgent(agentId);
                if (agent != null) {
                    sb.append("- 智能体: ").append(agent.getName()).append('\n');
                    // Conversation-pinned model wins over the agent default —
                    // mirrors the resolution order in AgentService, so /status
                    // never contradicts what /model just switched to.
                    if (pinned != null) {
                        sb.append("- 模型: ").append(pinned[0]).append(':').append(pinned[1])
                                .append("（会话指定）\n");
                    } else if (agent.getModelName() != null && !agent.getModelName().isBlank()) {
                        sb.append("- 模型: ").append(agent.getModelName()).append('\n');
                    }
                } else {
                    sb.append("- 智能体: 未找到（id=").append(agentId).append("）\n");
                }
            } catch (Exception e) {
                log.warn("Failed to load agent {} for /status: {}", agentId, e.getMessage());
                sb.append("- 智能体: 查询失败\n");
            }
        }
        try {
            sb.append("- 历史消息数: ").append(conversationService.countMessages(conversationId)).append('\n');
        } catch (Exception e) {
            log.warn("Failed to count messages for /status: {}", e.getMessage());
        }
        boolean running = streamTracker.isRunning(conversationId);
        sb.append("- 当前任务: ").append(running ? "进行中（可用 /stop 停止）" : "空闲").append('\n');
        int depth = mailboxDepth(conversationId);
        if (depth > 1) {
            sb.append("- 排队: 前面还有 ").append(depth - 1)
                    .append(" 条（发送 /new 可立即开启新会话）");
        } else {
            sb.append("- 排队: 无");
        }
        return sb.toString();
    }

    /**
     * Handle the /model command: list enabled chat models, pin one on this
     * conversation, or reset to the agent default. Listing and resetting work
     * without a bound agent; switching requires one because the pinned pair
     * only takes effect when the agent graph is built.
     */
    private String handleModelCommand(ChannelEntity channelEntity, String conversationId, String args) {
        if (modelConfigService == null) {
            return "⚠️ 模型管理服务不可用，请稍后再试。";
        }
        String arg = args == null ? "" : args.trim();
        if ("reset".equalsIgnoreCase(arg) || "恢复默认".equals(arg)) {
            conversationService.clearConversationModel(conversationId);
            return "✅ 已恢复默认模型（跟随智能体配置），下一条消息生效。";
        }
        List<ModelConfigEntity> models;
        try {
            models = modelConfigService.listEnabledModels();
        } catch (Exception e) {
            log.warn("Failed to list models for /model on {}: {}", conversationId, e.getMessage());
            return "⚠️ 查询模型列表失败，请稍后再试。";
        }
        if (arg.isEmpty() || "list".equalsIgnoreCase(arg)) {
            return buildModelListReply(models, conversationId);
        }
        return switchConversationModel(channelEntity, conversationId, arg, models);
    }

    /** Max rows shown by /model list — a full catalog can exceed 180 rows,
     *  which segments into several IM bubbles and buries the usage hint.
     *  Configurable via aiworker.channel.model-list-max-rows. */
    private String buildModelListReply(List<ModelConfigEntity> models, String conversationId) {
        if (models.isEmpty()) {
            return "当前没有已启用的对话模型，请先在控制台配置。";
        }
        String[] pinned = findPinnedModel(conversationId);
        StringBuilder sb = new StringBuilder("🧠 可用模型（/model <名称> 切换，/model reset 恢复默认）：\n");
        int shown = 0;
        for (ModelConfigEntity m : models) {
            if (shown >= modelListMaxRows) {
                break;
            }
            sb.append("- ").append(m.getProvider()).append(':').append(m.getModelName());
            if (pinned != null && pinned[0].equalsIgnoreCase(String.valueOf(m.getProvider()))
                    && pinned[1].equalsIgnoreCase(String.valueOf(m.getModelName()))) {
                sb.append("  ✅ 当前");
            }
            sb.append('\n');
            shown++;
        }
        if (models.size() > modelListMaxRows) {
            sb.append("…共 ").append(models.size())
                    .append(" 个已启用模型，仅展示前 ").append(modelListMaxRows)
                    .append(" 个；发送 /model <关键词> 搜索其余模型。\n");
        }
        sb.append(pinned == null
                ? "当前：跟随智能体默认模型"
                : "当前会话已指定：" + pinned[0] + ":" + pinned[1]);
        return sb.toString();
    }

    private String switchConversationModel(ChannelEntity channelEntity, String conversationId,
                                           String arg, List<ModelConfigEntity> models) {
        if (channelEntity == null || channelEntity.getAgentId() == null) {
            return "⚠️ 当前渠道未绑定智能体，请先在控制台绑定后再切换模型。";
        }
        String wantedProvider = null;
        String wantedName = arg;
        int colon = arg.indexOf(':');
        if (colon > 0 && colon < arg.length() - 1) {
            wantedProvider = arg.substring(0, colon).trim();
            wantedName = arg.substring(colon + 1).trim();
        }
        final String fProvider = wantedProvider;
        final String fName = wantedName;
        List<ModelConfigEntity> matches = models.stream()
                .filter(m -> fName.equalsIgnoreCase(m.getModelName()))
                .filter(m -> fProvider == null || fProvider.equalsIgnoreCase(m.getProvider()))
                .toList();
        if (matches.isEmpty()) {
            // No exact hit — treat the arg as a search keyword so users can
            // discover models the capped /model list didn't show.
            String keyword = fName.toLowerCase(Locale.ROOT);
            List<ModelConfigEntity> fuzzy = models.stream()
                    .filter(m -> String.valueOf(m.getModelName()).toLowerCase(Locale.ROOT).contains(keyword)
                            || String.valueOf(m.getProvider()).toLowerCase(Locale.ROOT).contains(keyword))
                    .limit(modelListMaxRows)
                    .toList();
            if (fuzzy.isEmpty()) {
                return "⚠️ 未找到已启用的模型「" + arg + "」，发送 /model 查看可用列表。";
            }
            StringBuilder sb = new StringBuilder("未找到精确匹配「").append(arg)
                    .append("」，相近的可用模型：\n");
            for (ModelConfigEntity m : fuzzy) {
                sb.append("- /model ").append(m.getProvider()).append(':')
                        .append(m.getModelName()).append('\n');
            }
            return sb.toString().stripTrailing();
        }
        if (matches.size() > 1) {
            StringBuilder sb = new StringBuilder("⚠️ 模型「").append(fName)
                    .append("」在多个 provider 下存在，请带上前缀再试：\n");
            for (ModelConfigEntity m : matches) {
                sb.append("- /model ").append(m.getProvider()).append(':').append(m.getModelName()).append('\n');
            }
            return sb.toString().stripTrailing();
        }
        ModelConfigEntity target = matches.get(0);
        try {
            // The magic-command layer runs before processMessage's
            // get-or-create, so a /model sent as the very first message must
            // create the conversation row itself — updateConversationModel
            // silently no-ops on a missing row.
            conversationService.getOrCreateSharedConversation(
                    conversationId, channelEntity.getAgentId(), channelEntity.getWorkspaceId());
            conversationService.updateConversationModel(
                    conversationId, target.getProvider(), target.getModelName());
        } catch (Exception e) {
            log.warn("Failed to pin model {} on {}: {}", arg, conversationId, e.getMessage());
            return "⚠️ 切换失败，请稍后再试。";
        }
        return "✅ 本会话模型已切换为 " + target.getProvider() + ":" + target.getModelName()
                + "，下一条消息生效。发送 /model reset 可恢复默认。";
    }

    /** Conversation-pinned (provider, model) pair, or null when unpinned/unavailable. */
    private String[] findPinnedModel(String conversationId) {
        try {
            ConversationEntity conv = conversationService.findByConversationId(conversationId);
            if (conv != null
                    && conv.getModelProvider() != null && !conv.getModelProvider().isBlank()
                    && conv.getModelName() != null && !conv.getModelName().isBlank()) {
                return new String[]{conv.getModelProvider(), conv.getModelName()};
            }
        } catch (Exception e) {
            log.debug("Failed to load pinned model for {}: {}", conversationId, e.getMessage());
        }
        return null;
    }

    private void cancelPending(String conversationId) {
        PendingMessage pending;
        synchronized (pendingMessages) {
            pending = pendingMessages.remove(conversationId);
        }
        if (pending != null && pending.timer != null) {
            pending.timer.cancel(false);
        }
    }

    /**
     * Build a per-turn accumulator wired to the stream tracker, so live Web
     * observers of an IM conversation receive the same event fan-out as Web
     * direct chats, and the persisted metadata matches byte-for-byte.
     */
    private AgentStreamAccumulator newAccumulator() {
        return new AgentStreamAccumulator(objectMapper, new AgentStreamAccumulator.Sink() {
            @Override
            public void broadcast(String conversationId, String eventName, Object payload) {
                streamTracker.broadcastObject(conversationId, eventName, payload);
            }

            @Override
            public void updatePhase(String conversationId, String phase) {
                streamTracker.updatePhase(conversationId, phase);
            }
        });
    }

    /** Map the accumulator's empty-string defaults back to SQL NULL. */
    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    /**
     * Send a progress narration as its own outgoing message. A failed send
     * must not abort the agent run — the final reply still goes out.
     */
    private void relayNarrationSafely(ChannelAdapter adapter, ChannelMessage message,
                                      String replyTarget, String narration) {
        try {
            renderReply(adapter, message, replyTarget, narration);
        } catch (Exception sendErr) {
            log.warn("[{}] Narration relay failed (non-fatal): {}",
                    adapter.getChannelType(), sendErr.getMessage());
        }
    }

    /**
     * 流式处理路径（渠道无关）
     * <p>
     * 事件流与渲染分离：
     * - Router 负责产生 StreamDelta 流（调用 AgentService）
     * - StreamingChannelAdapter 负责渲染（AI Card / 卡片更新 / 文本累积等）
     * - Router 负责后续的审批检查、消息持久化、事件发布
     */
    private Long processWithStreaming(ChannelMessage message, StreamingChannelAdapter streamingAdapter,
                                      String conversationId, Long agentId, String promptText,
                                      ChannelEntity channelEntity, ChatOrigin chatOrigin) {
        String channelType = streamingAdapter.getChannelType();
        log.info("[{}] Streaming processing started: conversationId={}", channelType, conversationId);

        try {
            // Step 1: 产生事件流（forward ChatOrigin so tools see channelId）
            Flux<AgentService.StreamDelta> stream = agentService.chatStructuredStream(
                    agentId, promptText, conversationId, message.getSenderId(), chatOrigin);

            // Feed every delta through the shared accumulator before the
            // adapter consumes the Flux. The accumulator builds the same
            // segments/toolCalls metadata the Web SSE path persists (so the
            // console renders the execution timeline for IM-routed turns),
            // mirrors tool/plan/content events to any live Web observer of
            // this conversation, and captures token usage + model
            // attribution. Internal bookkeeping events (_usage_final,
            // _routing_decision) are consumed inside the accumulator and
            // never reach subscribers.
            AgentStreamAccumulator accumulator = newAccumulator();
            Flux<AgentService.StreamDelta> mirroredStream = stream.doOnNext(delta ->
                    accumulator.accept(delta, conversationId));

            // Step 2: 委托渠道渲染（渠道内部消费 Flux 并处理 UI 更新）
            String finalContent = streamingAdapter.processStream(mirroredStream, message, conversationId);

            // Step 3: 审批检查 + 持久化（渠道无关逻辑，由 Router 统一处理）
            PendingApproval newPending = approvalService.findPendingByConversation(conversationId);
            if (newPending != null) {
                String replyTarget = resolveReplyTarget(message);
                // Same polymorphic dispatch as the non-streaming path — WeCom
                // renders a card, others render text. See the buildNotice +
                // sendApprovalNotice pair at the non-streaming call site above.
                var notice = approvalNotificationService.buildNotice(newPending);
                streamingAdapter.sendApprovalNotice(replyTarget, notice);
                log.info("[{}] Approval triggered during streaming (NOT saved to DB): tool={}",
                        channelType, newPending.getToolName());
            } else if (finalContent != null && !finalContent.isBlank()) {
                boolean isError = errorClassifier.isErrorReply(finalContent);
                String status = isError ? "error" : "completed";
                // Persist the full execution record — parts (text/thinking/
                // tool_call) and metadata (segments/toolCalls/plan/…) — so
                // the Web console renders IM-routed turns exactly like Web
                // direct chats. The content column keeps the adapter's final
                // text (the adapter may have post-processed it).
                MessageEntity saved = conversationService.saveMessage(
                        conversationId, "assistant", finalContent,
                        accumulator.toAssistantParts(), status,
                        accumulator.getPromptTokens(), accumulator.getCompletionTokens(),
                        accumulator.getCacheReadTokens(), accumulator.getCacheWriteTokens(),
                        accumulator.getReasoningTokens(),
                        blankToNull(accumulator.getRuntimeModelName()),
                        blankToNull(accumulator.getRuntimeProviderId()),
                        accumulator.toMetadataJson());
                if (!isError) {
                    publishConversationCompletedEvent(agentId, conversationId, promptText, finalContent, chatOrigin);
                }
                log.info("[{}] Streaming completed: contentLen={}, isError={}",
                        channelType, finalContent.length(), isError);

                // 流式回复完成后也触发语音回复
                String replyTarget = resolveReplyTarget(message);
                if (replyTarget != null) {
                    maybeGenerateVoiceReply(message, streamingAdapter, replyTarget,
                            conversationId, finalContent, channelEntity);
                }
                try {
                    streamingAdapter.onAgentCompleted(message);
                } catch (Exception hookErr) {
                    log.debug("[{}] onAgentCompleted hook failed (non-fatal): {}",
                            channelType, hookErr.getMessage());
                }
                return saved != null ? saved.getId() : null;
            }

        } catch (Exception e) {
            log.error("[{}] Streaming processing failed: {}", channelType, e.getMessage(), e);
            // Persist an error placeholder (status='error') so that the next
            // turn's history does not show a user → user sequence (which some
            // providers reject with 400). sanitizeForLlm filters this row out
            // before the LLM sees it, so it costs nothing at the prompt layer.
            try {
                conversationService.saveMessage(conversationId, "assistant",
                        "[错误] " + e.getMessage(), null, "error");
            } catch (Exception persistErr) {
                log.warn("[{}] Failed to persist error placeholder: {}",
                        channelType, persistErr.getMessage());
            }
            try {
                String errorTarget = resolveReplyTarget(message);
                sendReply(streamingAdapter, message, errorTarget, "抱歉，流式处理失败：" + e.getMessage());
            } catch (Exception sendErr) {
                log.error("[{}] Failed to send streaming error message: {}", channelType, sendErr.getMessage());
            }
        }
        return null;
    }


    // ==================== 审批重放 ====================

    /**
     * 重放被审批阻塞的工具调用
     * <p>
     * 接收已消费的审批记录（由 resolveAndConsume 原子获取），通过 AgentService.chatWithReplay 重新执行工具。
     * 重放前清理 DB 中的审批占位消息，防止 LLM 看到残留文本后重新发起工具调用（死循环根因）。
     */
    private void replayApprovedToolCall(PendingApproval consumed, String conversationId,
                                         ChannelAdapter adapter, ChannelMessage triggerMessage,
                                         ChannelEntity channelEntity) {
        String replyTarget = resolveReplyTarget(triggerMessage);
        Long agentId = channelEntity.getAgentId();

        // Notify the user that the approval went through. Persist + broadcast so a
        // Web mirror of the same conversationId sees the resolution; otherwise this
        // hint would only land in the IM channel and the Web admin console would
        // show the replay reply with no preceding "approved" marker.
        String approveHint = "✅ 已批准执行工具: " + consumed.getToolName();
        persistAndBroadcastApprovalHint(conversationId, approveHint,
                "approved", consumed.getPendingId(), consumed.getToolName());
        sendReply(adapter, triggerMessage, replyTarget, approveHint);

        // 清理 DB 中残留的审批占位消息
        conversationService.removeApprovalPlaceholders(conversationId);

        // 简化 replay prompt（不重复工具名，防止 LLM 误解）
        String replayPrompt = "继续执行已批准的工具调用。";

        try {
            // RFC-063r §2.12: prefer the persisted Memento (covers
            // cross-restart approval where the channel session changed) and
            // only fall back to rebuilding from the current inbound message
            // when no snapshot was captured (legacy rows from before this PR).
            ChatOrigin replayOrigin = approvalService.restoreChatOrigin(consumed.getChatOrigin());
            if (replayOrigin == ChatOrigin.EMPTY) {
                replayOrigin = chatOriginFactory.from(
                        channelEntity, triggerMessage, conversationId, /* workspaceBasePath */ null);
            }
            replayOrigin = consumed.restoreProvenance(replayOrigin);
            AgentService.ChatResult replayResult = agentService.chatWithReplayWithUsage(
                    agentId, replayPrompt, conversationId, consumed.getToolCallPayload(), replayOrigin);
            String reply = replayResult.content();

            // Persist the replay result. If the LLM 400'd during replay,
            // the error reply must also get status='error' — otherwise the
            // next turn's history would re-feed the error placeholder back
            // into the prompt and re-trigger the same failure.
            boolean isError = errorClassifier.isErrorReply(reply);
            conversationService.saveMessage(conversationId, "assistant", reply, null,
                    isError ? "error" : "completed",
                    replayResult.promptTokens(), replayResult.completionTokens(),
                    replayResult.runtimeModel(), replayResult.runtimeProvider());

            // 发送回复
            renderReply(adapter, triggerMessage, replyTarget, reply);

            log.info("[{}] Replay completed: tool={}, replyLen={}",
                    adapter.getChannelType(), consumed.getToolName(), reply.length());
        } catch (Exception e) {
            log.error("[approval-replay] Replay failed: {}", e.getMessage(), e);
            String errHint = "❌ 工具执行失败: " + e.getMessage();
            persistAndBroadcastApprovalHint(conversationId, errHint, null, null, null);
            sendReply(adapter, triggerMessage, replyTarget, errHint);
        }
    }

    /**
     * Persist an approval-related hint as an assistant message and best-effort
     * broadcast it to any live SSE viewer of the conversation.
     * <p>
     * Without this, IM-driven approve/deny only reaches the originating IM
     * channel via {@code adapter.sendMessage(...)} — a Web mirror of the same
     * conversationId has no record of the resolution because nothing lands in
     * {@code aiworker_message} and no SSE event is emitted. The hint then "vanishes"
     * from the Web admin console even though it shows up on the user's phone.
     * <p>
     * Persistence is the load-bearing fix (Web reload picks it up). Broadcast
     * is best-effort: if no SSE stream is currently registered for the
     * conversation, the broadcast no-ops silently — that's the common case
     * since IM-driven clicks rarely race with an active web subscriber.
     *
     * @param conversationId conversation owning the hint
     * @param hint           text to render as an assistant bubble
     * @param decision       "approved" / "denied" / "cancelled" / null (skips the
     *                       structured resolved event when null, e.g. on replay error)
     * @param pendingId      pending approval id; null when not applicable
     * @param toolName       tool name for the structured event; null when not applicable
     */
    private void persistAndBroadcastApprovalHint(String conversationId, String hint,
                                                  String decision, String pendingId,
                                                  String toolName) {
        try {
            conversationService.saveMessage(conversationId, "assistant", hint, null, "completed");
        } catch (Exception e) {
            log.warn("[approval-hint] saveMessage failed for conv={}: {}",
                    conversationId, e.getMessage());
        }
        try {
            if (decision != null) {
                streamTracker.broadcastObject(conversationId, "tool_approval_resolved", Map.of(
                        "pendingId", pendingId == null ? "" : pendingId,
                        "decision", decision,
                        "toolName", toolName == null ? "" : toolName,
                        "timestamp", System.currentTimeMillis()
                ));
            }
            streamTracker.broadcastObject(conversationId, "message_start",
                    Map.of("role", "assistant"));
            streamTracker.broadcastObject(conversationId, "content_delta",
                    Map.of("delta", hint));
            streamTracker.broadcastObject(conversationId, "message_complete",
                    Map.of("status", "completed"));
        } catch (Exception e) {
            // Broadcast is best-effort; a missing run state is the common case.
            log.debug("[approval-hint] broadcast skipped/failed for conv={}: {}",
                    conversationId, e.getMessage());
        }
    }

    /**
     * 从 PendingApproval 元数据构建 IM 友好的审批通知（委托给 ApprovalNotificationService）
     */
    private String buildApprovalNotice(PendingApproval pending) {
        return approvalNotificationService.buildApprovalText(pending);
    }

    /**
     * Publish the conversation-completed event (triggers async memory extraction).
     * Delegates to {@link ConversationCompletionPublisher} so the try/catch and
     * messageCount lookup no longer live here.
     */
    private void publishConversationCompletedEvent(Long agentId, String conversationId,
                                                    String userMessage, String assistantReply,
                                                    ChatOrigin origin) {
        // Attribute the memory write to the same external sender the read path
        // recalled for, so per-sender IM memory is both written and recalled
        // under the same owner key.
        completionPublisher.publishForOrigin(agentId, conversationId, userMessage, assistantReply,
                "channel", origin);
    }

    // ==================== 流式处理（Web 渠道专用，不走队列） ====================

    /**
     * 路由消息并使用流式处理（用于支持流式的渠道，如 Web）
     */
    public Flux<String> routeStream(ChannelMessage message, ChannelEntity channelEntity) {
        ChannelEntity fresh = freshChannelEntity(channelEntity);
        if (fresh == null) {
            return Flux.error(new IllegalStateException("Channel no longer exists"));
        }
        if (Boolean.FALSE.equals(fresh.getEnabled())) {
            return Flux.error(new IllegalStateException("Channel is disabled"));
        }
        channelEntity = fresh;
        Long agentId = channelEntity.getAgentId();
        if (agentId == null) {
            return Flux.error(new IllegalStateException("Channel has no associated agent"));
        }

        String conversationId = buildConversationId(message, channelEntity.getId());
        String username = message.getSenderName() != null ? message.getSenderName() : message.getSenderId();

        conversationService.getOrCreateConversation(conversationId, agentId, username, channelEntity.getWorkspaceId());
        List<MessageContentPart> parts = message.getContentParts();
        // Mirror processMessage's group attribution for the streaming path
        // (Web channel today; future streaming IM channels inherit it).
        String attributedContent = applyGroupTag(message, message.getContent());
        MessageEntity savedUserMessage = conversationService.saveMessage(conversationId, "user", attributedContent,
                withGroupTagInTextPart(message, parts));

        String promptText = buildPromptFromParts(message.getContent(), parts, message.getInputMode());
        promptText = applyGroupTag(message, promptText);
        // RFC-063r §2.5: forward ChatOrigin so tools created during this
        // streaming conversation inherit channel binding.
        ChatOrigin origin = chatOriginFactory.from(
                channelEntity, message, conversationId, /* workspaceBasePath */ null)
                .withUserMessageId(savedUserMessage != null ? savedUserMessage.getId() : null);
        return agentService.chatStream(agentId, promptText, conversationId, origin);
    }

    // ==================== 优雅关闭 ====================

    /**
     * 优雅关闭：停止防抖调度器和所有消费线程
     */
    public void shutdown() {
        log.info("Shutting down ChannelMessageRouter...");
        shutdown = true;

        // 1. 关闭防抖调度器
        debounceScheduler.shutdownNow();

        // 2. 清理残留的 pending 消息
        synchronized (pendingMessages) {
            pendingMessages.forEach((convId, pending) -> {
                if (pending.timer != null) {
                    pending.timer.cancel(false);
                }
                log.warn("Dropping pending debounced message for conversation: {}", convId);
            });
            pendingMessages.clear();
        }

        // 3. 关闭每个渠道的消费线程池：shutdown -> 等待 5 秒 -> shutdownNow
        channelExecutors.forEach((channelType, executor) -> {
            log.info("[{}] Shutting down consumer threads...", channelType);
            executor.shutdown();
            try {
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    log.warn("[{}] Consumer threads did not terminate in 5s, forcing shutdown", channelType);
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        });

        channelExecutors.clear();
        channelQueues.clear();
        mailboxes.forEach((convId, mailbox) -> mailbox.close());
        mailboxes.clear();
        lastBusyAckMs.clear();
        quoteIndex.clear();

        // 4. 关闭语音回复线程池
        voiceReplyExecutor.shutdownNow();

        log.info("ChannelMessageRouter shutdown complete");
    }

    // ==================== 工具方法 ====================

    /**
     * Re-read the channel row from the database so the rest of the message
     * pipeline sees current routing metadata (agentId, workspaceId, identityJson)
     * rather than the snapshot captured when the adapter was constructed.
     *
     * <p>Failure semantics:
     * <ul>
     *   <li><b>Channel deleted</b> — {@link ChannelService#getChannel} throws
     *       a {@link aiworkerException} with {@code msgKey="err.channel.not_found"}.
     *       We return {@code null} so the caller drops the message: the channel
     *       no longer exists, routing the message would land it against a row
     *       that's been removed.</li>
     *   <li><b>Transient lookup failure</b> — any other exception (DB blip,
     *       NPE in mapper, …). We fall back to the snapshot so an isolated
     *       infrastructure hiccup doesn't black-hole live traffic.</li>
     * </ul>
     *
     * <p>{@code enabled=false} is NOT handled here — that's an admin decision
     * the callers check separately, with channel-type-specific logging.
     */
    private ChannelEntity freshChannelEntity(ChannelEntity snapshot) {
        if (snapshot == null || snapshot.getId() == null) {
            return snapshot;
        }
        try {
            ChannelEntity latest = channelService.getChannel(snapshot.getId());
            return latest != null ? latest : snapshot;
        } catch (aiworkerException biz) {
            if ("err.channel.not_found".equals(biz.getMsgKey())) {
                log.warn("Channel id={} no longer exists; dropping incoming message",
                        snapshot.getId());
                return null;
            }
            log.debug("Transient channel lookup failure id={}, using snapshot: {}",
                    snapshot.getId(), biz.getMessage());
            return snapshot;
        } catch (Exception e) {
            log.debug("Failed to refresh ChannelEntity id={}, using snapshot: {}",
                    snapshot.getId(), e.getMessage());
            return snapshot;
        }
    }

    /**
     * 构建会话 ID
     * 格式：{channelType}:{chatId 或 senderId}
     * 格式采用 {channelType}:{identifier} 命名规则
     */
    /**
     * Build the conversation id for an inbound channel message.
     *
     * <p>The id is scoped by {@code channelId} so the same sender reaching two
     * different workspaces' same-type channels (e.g. two separate wecom channels)
     * no longer collapses into one shared conversation row. {@code channelId} is
     * the {@code ChannelEntity} primary key, which binds to exactly one workspace.
     *
     * <p>Format: {@code {channelType}:{channelId}:{chatId|senderId}}. When
     * {@code channelId} is null (defensive; the routed channel row always has an
     * id) the legacy {@code {channelType}:{identifier}} form is used so nothing
     * NPEs — those ids remain workspace-ambiguous but that path is not reachable
     * for a persisted channel.
     */
    private String buildConversationId(ChannelMessage message, Long channelId) {
        String identifier = message.getChatId() != null ? message.getChatId() : message.getSenderId();
        if (channelId == null) {
            return message.getChannelType() + ":" + identifier;
        }
        return message.getChannelType() + ":" + channelId + ":" + identifier;
    }

    /**
     * Read-only existence check for a conversation by its logical id. Used by
     * adapters that need to alias a legacy conversationId scheme to a new one
     * without rewriting stored rows (e.g. Feishu group session-id migration).
     */
    public boolean conversationExists(String conversationId) {
        return conversationService.findByConversationId(conversationId) != null;
    }

    /**
     * The conversation id an inbound message for {@code baseConversationId}
     * will be routed to, evaluated without claiming the message or refreshing
     * activity. Adapters use it to pick the media directory before the
     * {@link ChannelMessage} (and therefore the router) exists; the router's
     * own {@link ChannelConversationRotation#onInbound} then lands on the same
     * id. Returns the base id unchanged when rotation is not wired.
     */
    public String previewInboundConversationId(String baseConversationId) {
        if (conversationRotation == null || baseConversationId == null) {
            return baseConversationId;
        }
        return conversationRotation.preview(baseConversationId);
    }

    /**
     * Build a sender-attribution tag for group messages. Returns
     * {@code [@senderName]} when the message is from a multi-user channel
     * context (chatId is set), else {@code null} for 1:1 chats.
     *
     * <p>Without this tag, three users asking three different questions in
     * the same group conversation collapse into an unattributed wall of
     * "user:" turns and the LLM can no longer tell who is asking what —
     * it answers based on the most-recent text and ignores the rest.
     * Single chats are unaffected because chatId is null there.
     *
     * <p>Prefer {@code senderName} when populated; otherwise fall back to
     * {@code senderId}. WeCom currently sets both to the same opaque
     * openid which is still useful for disambiguation; future channels
     * (DingTalk, Slack) carry friendlier display names that flow through
     * unchanged.
     *
     * @return sender tag like {@code [@Alice]}, or {@code null} if the
     *         message is not from a group context.
     */
    static String buildGroupTag(ChannelMessage message) {
        if (message == null) return null;
        String chatId = message.getChatId();
        if (chatId == null || chatId.isBlank()) return null;
        String name = (message.getSenderName() != null && !message.getSenderName().isBlank())
                ? message.getSenderName() : message.getSenderId();
        if (name == null || name.isBlank()) return null;
        return "[@" + name + "]";
    }

    /**
     * Apply {@link #buildGroupTag} to {@code content}. Idempotent: if
     * {@code content} already starts with the tag (e.g. an upstream
     * adapter has pre-attributed it), returns it unchanged so we don't
     * double-stamp. No-op for single chats.
     */
    static String applyGroupTag(ChannelMessage message, String content) {
        String tag = buildGroupTag(message);
        if (tag == null) return content;
        // Empty content: leave empty rather than persist or prompt with a
        // bare "[@Alice]" — the message had no payload to attribute.
        if (content == null || content.isEmpty()) return content;
        if (content.startsWith(tag)) return content;
        return tag + " " + content;
    }

    /**
     * Mirror {@link #applyGroupTag} into a copy of the first text content part
     * so the chat bubble (which prefers {@code contentParts}) shows the same
     * sender attribution as the conversation list (which uses {@code content}).
     *
     * <p>Returns a shallow-copied list: the original parts are left untouched
     * so prompt construction stays single-tagged. No-op outside groups or
     * when the text part already starts with the tag (idempotent).
     */
    static List<MessageContentPart> withGroupTagInTextPart(ChannelMessage message,
                                                           List<MessageContentPart> parts) {
        String tag = buildGroupTag(message);
        if (tag == null || parts == null || parts.isEmpty()) return parts;

        List<MessageContentPart> copy = new java.util.ArrayList<>(parts);
        for (int i = 0; i < copy.size(); i++) {
            MessageContentPart part = copy.get(i);
            if (part == null || !"text".equals(part.getType())) continue;
            String text = part.getText();
            if (text == null || text.isEmpty() || text.startsWith(tag)) return parts; // 已带标签则不重复处理
            MessageContentPart tagged = new MessageContentPart();
            org.springframework.beans.BeanUtils.copyProperties(part, tagged);
            tagged.setText(tag + " " + text);
            copy.set(i, tagged);
            return copy;
        }
        return parts;
    }

    /**
     * Decision helper for the debounce merger: should an incoming message
     * from {@code incomingSender} merge into a pending buffer started by
     * {@code existingSender}? True only when the senders match — different
     * senders in the same conversation (a group context) must NOT merge,
     * else the second user's text gets attributed to the first.
     *
     * <p>Null-handling: a null {@code existingSender} means "no buffer to
     * merge into" so the answer is always false; a null
     * {@code incomingSender} (rare, but seen in test fixtures) is also
     * not allowed to silently merge — returning false routes to the
     * "create new pending" branch which is safe.
     */
    static boolean isSameSender(String existingSender, String incomingSender) {
        if (existingSender == null || incomingSender == null) return false;
        return existingSender.equals(incomingSender);
    }

    /**
     * 确定回复目标
     * 优先使用 replyToken（渠道特有的回复标识），其次 chatId，最后 senderId
     */
    private String resolveReplyTarget(ChannelMessage message) {
        if (message.getReplyToken() != null) {
            return message.getReplyToken();
        }
        return message.getChatId() != null ? message.getChatId() : message.getSenderId();
    }

    /**
     * 本次入站消息的引用上下文：所有外发消息都带上它。
     * <p>
     * 有原生回复能力的渠道（飞书 / 企业微信 / Slack / QQ / Telegram）据此把消息
     * 挂到用户那条消息上；其余渠道由适配器在正文前加「回复某某：原消息摘要」。
     */
    private SendContext replyContext(ChannelMessage message) {
        return SendContext.forReply(ReplyReference.from(message));
    }

    /** 发送短消息（回执 / 审批提示 / 错误），附带入站消息引用。 */
    private void sendReply(ChannelAdapter adapter, ChannelMessage message, String target, String content) {
        if (target == null) {
            return;
        }
        adapter.sendMessage(target, content, replyContext(message));
    }

    /** 渲染并发送回复，附带入站消息引用。 */
    private void renderReply(ChannelAdapter adapter, ChannelMessage message, String target, String content) {
        if (target == null) {
            return;
        }
        adapter.renderAndSend(target, content, replyContext(message));
    }

    /**
     * 从 contentParts 构建完整 prompt 文本。
     * 文本直接拼接；媒体类型生成描述性占位符，让 Agent 知道用户发送了什么。
     * 语音输入时注入场景提示词，引导 Agent 用简短口语化方式回复。
     */
    private String buildPromptFromParts(String fallbackContent, List<MessageContentPart> parts, String inputMode) {
        if (parts == null || parts.isEmpty()) {
            return fallbackContent != null ? fallbackContent : "";
        }
        StringBuilder sb = new StringBuilder();
        for (MessageContentPart part : parts) {
            if (part == null || part.getType() == null) continue;
            switch (part.getType()) {
                case "text" -> appendLine(sb, part.getText());
                case "image" -> appendLine(sb, "[用户发送了图片" + descMedia(part) + "]");
                case "file" -> appendLine(sb, "[用户发送了文件: " + safe(part.getFileName()) + "]");
                case "audio" -> appendLine(sb, "[用户发送了音频" + descMedia(part) + "]");
                case "video" -> appendLine(sb, "[用户发送了视频" + descMedia(part) + "]");
                default -> appendLine(sb, part.getText());
            }
        }
        String result = sb.toString().trim();
        if (result.isEmpty()) {
            return fallbackContent != null ? fallbackContent : "";
        }
        // 语音场景：注入提示词让 Agent 回复更简短口语化
        if ("voice".equals(inputMode)) {
            result = "[用户通过语音输入，请用简短口语化的方式回复]\n" + result;
        }
        return result;
    }

    private void appendLine(StringBuilder sb, String text) {
        if (text == null || text.isBlank()) return;
        if (!sb.isEmpty()) sb.append('\n');
        sb.append(text);
    }

    private String descMedia(MessageContentPart part) {
        if (part.getFileName() != null && !part.getFileName().isBlank()) {
            return ": " + part.getFileName();
        }
        return "";
    }

    private String safe(String s) {
        return s == null ? "" : s;
    }

    // ==================== 语音回复（TTS）====================

    /** TTS 异步工作线程池 */
    private final ExecutorService voiceReplyExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "voice-reply-worker");
        t.setDaemon(true);
        return t;
    });

    /**
     * 根据消息上下文和渠道配置，判断是否需要生成语音回复。
     * 若需要，异步合成 TTS 并通过渠道发送音频文件。
     * <p>
     * 设计原则（借鉴 OpenClaw）：
     * - 文本先行，语音异步追加，不阻塞用户体验
     * - 短回复（<10字）跳过 TTS（不值得合成）
     * - TTS 失败静默降级，不影响已发出的文本回复
     */
    private void maybeGenerateVoiceReply(ChannelMessage message, ChannelAdapter adapter,
                                          String replyTarget, String conversationId,
                                          String replyText, ChannelEntity channelEntity) {
        if (!shouldGenerateVoiceReply(message, channelEntity, replyText)) {
            return;
        }

        voiceReplyExecutor.submit(() -> {
            try {
                // 读取渠道级语音配置
                Map<String, Object> channelConfig = parseChannelConfig(channelEntity.getConfigJson());
                String voiceName = channelConfig.getOrDefault("voice_name", "").toString();
                double voiceSpeed = 1.0;
                Object speedObj = channelConfig.get("voice_speed");
                if (speedObj instanceof Number n) voiceSpeed = n.doubleValue();

                // 调用 TtsService 合成
                Map<String, Object> result = ttsService.synthesize(
                        conversationId, replyText,
                        voiceName.isBlank() ? null : voiceName,
                        voiceSpeed, "mp3");

                if (!Boolean.TRUE.equals(result.get("success"))) {
                    log.debug("[voice-reply] TTS synthesis failed: {}", result.get("error"));
                    return;
                }

                // 构建音频 MessageContentPart
                String audioUrl = (String) result.get("audioUrl");
                String fileName = Paths.get(audioUrl).getFileName().toString();
                // TTS output may live under a workspace-scoped dir or the legacy
                // default dir — probe each candidate root to find the file.
                Path audioPath = resolveVoiceReplyAudio(conversationId, fileName);

                if (audioPath == null) {
                    log.warn("[voice-reply] TTS output file not found for conversation {} ({})", conversationId, fileName);
                    return;
                }

                MessageContentPart audioPart = new MessageContentPart();
                audioPart.setType("audio");
                audioPart.setFileName(fileName);
                audioPart.setPath(audioPath.toString());
                audioPart.setContentType("audio/mpeg");

                adapter.sendContentParts(replyTarget, List.of(audioPart));
                log.info("[voice-reply] Sent to {} via {}: {} ({}KB)",
                        replyTarget, adapter.getChannelType(), fileName,
                        Files.size(audioPath) / 1024);

            } catch (Exception e) {
                // 静默降级：TTS 失败不影响已发出的文本回复
                log.warn("[voice-reply] Failed for conversation {}: {}", conversationId, e.getMessage());
            }
        });
    }

    /**
     * Resolve the TTS audio file across every candidate upload root. Returns the
     * first existing match, or {@code null} when the file is absent under every
     * root. Used by the voice-reply path so workspace-scoped and legacy default
     * outputs are both found.
     */
    private Path resolveVoiceReplyAudio(String conversationId, String fileName) {
        if (chatUploadLocationResolver != null) {
            // Probes every candidate root and both layouts (flat + date
            // sub-directories), so TTS files written under a per-day dir resolve.
            Path found = chatUploadLocationResolver.resolveExistingFile(conversationId, fileName);
            if (found != null) {
                return found;
            }
        }
        // Fallback to the legacy default dir when the resolver is absent
        // (e.g. direct-construction unit tests). Sanitize the id for the path
        // segment so it matches the write side.
        Path legacy = StorageLocations.resolve("chat-uploads",
                ChatUploadLocationResolver.sanitizeSegment(conversationId), fileName);
        return Files.exists(legacy) ? legacy : null;
    }

    /**
     * 判断是否需要为此消息生成语音回复
     */
    private boolean shouldGenerateVoiceReply(ChannelMessage message, ChannelEntity channelEntity,
                                              String replyText) {
        // 1. TTS 全局开关
        if (!ttsService.isTtsEnabled()) return false;

        // 2. 回复内容过短或为空，跳过 TTS（借鉴 OpenClaw: <10字不合成）
        if (replyText == null || replyText.trim().length() < 10) return false;

        // 3. 读取渠道级语音回复模式
        Map<String, Object> channelConfig = parseChannelConfig(channelEntity.getConfigJson());
        String voiceMode = channelConfig.getOrDefault("voice_reply_mode", "off").toString();

        if ("off".equals(voiceMode)) return false;
        if ("always".equals(voiceMode)) return true;

        // 4. auto 模式：仅当用户通过语音输入时回语音
        return "auto".equals(voiceMode) && "voice".equals(message.getInputMode());
    }

    /**
     * String lookup on the channel's configJson — trims, treats blank as
     * unset, and falls back to {@code defaultValue} so callers never have to
     * null-check a policy key.
     */
    private String channelConfigString(ChannelEntity channelEntity, String key, String defaultValue) {
        if (channelEntity == null) {
            return defaultValue;
        }
        Object value = parseChannelConfig(channelEntity.getConfigJson()).get(key);
        if (value == null) return defaultValue;
        String text = value.toString().trim();
        return text.isEmpty() ? defaultValue : text;
    }

    /**
     * Boolean lookup on the channel's configJson. Accepts Boolean or String
     * values, mirroring the adapter-side config parsing rules, so the router
     * and the adapters read the same key identically.
     */
    private boolean channelConfigBoolean(ChannelEntity channelEntity, String key, boolean defaultValue) {
        Object value = parseChannelConfig(channelEntity.getConfigJson()).get(key);
        if (value instanceof Boolean b) return b;
        if (value instanceof String s && !s.isBlank()) return Boolean.parseBoolean(s.trim());
        return defaultValue;
    }

    /**
     * webhook 接入的渠道，事件由平台投递到任意实例，进程内登记表无法
     * 保证跨节点「只处理一次」，因此认领强制走持久化存储。
     * 没有显式 {@code connection_mode} 的渠道按各自默认（长连接）处理。
     */
    private boolean isWebhookChannel(ChannelEntity channelEntity) {
        if (channelEntity == null) return false;
        Object mode = parseChannelConfig(channelEntity.getConfigJson()).get("connection_mode");
        return mode != null && "webhook".equalsIgnoreCase(mode.toString().trim());
    }

    /**
     * 解析 Channel 的 configJson 为 Map
     */
    private Map<String, Object> parseChannelConfig(String configJson) {
        if (configJson == null || configJson.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(configJson, new TypeReference<>() {});
        } catch (Exception e) {
            log.debug("[voice-reply] Failed to parse channel config: {}", e.getMessage());
            return Map.of();
        }
    }
}
