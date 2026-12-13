package com.aiworker.channel.feishu;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lark.oapi.event.EventDispatcher;
import com.lark.oapi.service.im.ImService;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import com.aiworker.agent.AgentService.StreamDelta;
import com.aiworker.channel.AbstractChannelAdapter;
import com.aiworker.config.StorageLocations;
import com.aiworker.channel.ChannelMessage;
import com.aiworker.workspace.core.service.ChatUploadLocationResolver;
import com.aiworker.channel.ChannelMessageRouter;
import com.aiworker.channel.ExponentialBackoff;
import com.aiworker.channel.ProvisionalContentTracker;
import com.aiworker.channel.ReplyReference;
import com.aiworker.channel.SendContext;
import com.aiworker.channel.StreamingChannelAdapter;
import com.aiworker.channel.media.GeneratedFileScrubber;
import com.aiworker.channel.media.MediaSource;
import com.aiworker.channel.media.MediaUploadException;
import com.aiworker.channel.media.MediaUploadRequest;
import com.aiworker.channel.media.MediaUploadResult;
import com.aiworker.channel.model.ChannelEntity;
import com.aiworker.workspace.conversation.model.MessageContentPart;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 飞书渠道适配器
 * <p>
 * 飞书渠道实现：
 * - 接入模式：WebSocket 长连接（默认，无需公网 IP）或 Event Subscription（HTTP 回调）
 * - 发送方式：通过 Open API 发送消息
 * - 消息去重：基于 message_id 防止重复处理
 * - 引用消息：自动拉取 parent_id 对应的父消息内容并注入上下文
 * <p>
 * 配置项（configJson）：
 * - app_id: 飞书应用 App ID
 * - app_secret: 飞书应用 App Secret
 * - connection_mode: 接入模式 "websocket"（默认）或 "webhook"
 * - domain: "feishu"（默认）或 "lark"（国际版）
 * - encrypt_key: 事件加密密钥（webhook 模式必填）
 * - verification_token: 事件验证 Token（webhook 模式可选）
 * - enable_reaction: 是否在收到消息后添加表情反应（默认 true）
 * - enable_nickname_cache: 发送者不在 mentions 中时是否用 Contact API 获取真名（默认 true，需 contact:user.base:readonly）
 * - media_download_enabled: 是否下载消息中的媒体文件（默认 false）
 * - enable_quoted_context: 是否拉取被引用消息内容注入到 prompt（默认 true）
 * - silent_disconnect_threshold_seconds: WebSocket 静默断连阈值（默认 1800，0 禁用）
 * - stale_event_threshold_seconds: 过滤旧事件阈值（默认 30，0 禁用）
 * - card_format: 卡片格式化模式 "auto"（默认）| "always" | "never"
 *               auto: 根据内容自动检测；always: 全部包卡片；never: 全部纯文本（降级/调试用）
 * - card_header: Markdown 卡片 header 文案，默认 "AI 助手"；设为空串可隐藏 header
 * - card_streaming_enabled: 是否启用 CardKit 流式卡片（默认 true）
 * - stream_progress: 是否在流式卡片中展示执行轨迹（默认 true）
 * - filter_thinking: 是否隐藏原始思考文本（默认 true；状态与阶段轨迹仍展示）
 * - filter_tool_messages: 是否隐藏工具名称与逐项状态（默认 true；仍展示汇总数量）
 * - require_mention: 群聊中是否需要 @机器人 才响应（默认 true；私聊不受影响）
 *               true: 仅当消息中 @了机器人才处理；通过飞书 mentions 字段精确判断，无需配置 botPrefix
 *               false: 群里有任何发言都响应（旧行为）
 *
 * @author aiworker Team
 */
@Slf4j
public class FeishuChannelAdapter extends AbstractChannelAdapter implements StreamingChannelAdapter {

    public static final String CHANNEL_TYPE = "feishu";

    private HttpClient httpClient;
    /** Written under {@link #tokenLock}, read lock-free by every outbound call. */
    private volatile String tenantAccessToken;
    /** Epoch millis at which the current token stops being used (expiry minus 5 min). */
    private volatile long tokenExpireTime;

    /** Serializes tenant token refresh (scheduled + lazy paths). */
    private final java.util.concurrent.locks.ReentrantLock tokenLock =
            new java.util.concurrent.locks.ReentrantLock();

    /** Failures within this window reuse the previous token instead of retrying. */
    static final long TOKEN_FAILURE_BACKOFF_MS = 30_000L;

    /**
     * Timestamp of the last failed refresh. While inside
     * {@link #TOKEN_FAILURE_BACKOFF_MS}, {@link #ensureTokenValid()} returns
     * immediately (keeping the old token if any) so a Feishu auth outage does
     * not turn every outbound call into another token-endpoint roundtrip.
     */
    private volatile long tokenLastFailureMs = 0L;

    /** 定时 Token 刷新任务 */
    private ScheduledFuture<?> tokenRefreshFuture;

    /** 出站发送队列（令牌桶 + 有界 lane）；随渠道启停。 */
    private volatile FeishuSendQueue sendQueue;

    /** 卡片发送最多等待多久再降级（队列 + 频控 + HTTP）。 */
    private static final long CARD_SEND_WAIT_SECONDS = 60L;

    /**
     * 群内 bot 别名缓存：chatId → 学到的别名集合（openId / unionId / userId / name）。
     * <p>飞书 SDK 投递的 mention 里，bot 的标识可能是群内自定义别名（{@code ou_357e...} / 自定义名称），
     * 而不是 {@code /bot/v3/info} 返回的全局 openId / app_name。我们在双投递场景下
     * 机会性地学习这些别名，后续单事件投递的消息就能命中缓存。
     */
    private final ConcurrentHashMap<String, Set<String>> chatBotAliases = new ConcurrentHashMap<>();

    /** Max learned aliases retained per chat, to bound memory on busy groups. */
    private static final int CHAT_ALIAS_MAX = 64;

    /**
     * Per-messageId mention tracker（带 TTL）。
     * <p>飞书 SDK 经常对同一条消息双投递：一份 mentions 含 bot 的<em>全局身份</em>（来自 /bot/v3/info），
     * 另一份含 bot 的<em>群内别名</em>。我们累积同一 messageId 下<em>单 mention</em>投递看到的标识，
     * 一旦其中任何一份被识别为 @bot，就把累积的标识写入 {@link #chatBotAliases}。
     * <p>只累积单 mention 投递是有意为之：多 mention 投递（如 {@code @bot @某人}）会把 bot 与
     * 被同时 @ 的人混在一起，无法区分，若整体学习会把人误学成 bot 别名，导致之后 @ 该人的消息
     * 被误判为 @bot。而飞书双投递里 bot 别名那一份本身就是单 mention，所以这样既安全又不丢功能。
     */
    private final ConcurrentHashMap<String, MentionTrack> mentionTracker = new ConcurrentHashMap<>();

    /** mention tracker 条目 TTL（60s 远大于双投递的真实间隔，几个 ms 级别）。 */
    private static final long MENTION_TRACK_TTL_MS = 60_000L;

    /** Package-private for testing. */
    static final class MentionTrack {
        final Set<String> seenIds = ConcurrentHashMap.newKeySet();
        final long createdAtMs = System.currentTimeMillis();
        volatile boolean matched = false;
        /** 最近一次判定的命中来源，供闸门单行日志使用。 */
        volatile MentionMatch source = MentionMatch.NONE;
    }

    /** WebSocket 客户端（websocket 模式） */
    private volatile com.lark.oapi.ws.Client wsClient;

    /** WebSocket 连接线程 */
    private volatile Thread wsThread;

    /**
     * 入站工作池：SDK 事件线程只做 app_id 校验与投递，媒体下载 / STT /
     * 联系人查询 / 路由等同步 IO 全部在虚拟线程执行，避免回调被拖住。
     */
    private volatile java.util.concurrent.ExecutorService inboundExecutor;

    /** 同时处理的入站事件上限；超限时短暂等待后回退到调用线程（背压，不丢消息）。 */
    private volatile java.util.concurrent.Semaphore inboundPermits;

    private static final long INBOUND_PERMIT_WAIT_MS = 200L;

    private static final long DEFAULT_INBOUND_MAX_CONCURRENT = 64L;

    /** 表情反应等 best-effort 出站：有界队列 + 丢弃，绝不阻塞入站线程。 */
    private volatile java.util.concurrent.ThreadPoolExecutor reactionExecutor;

    /** WebSocket 静默断连看门狗：定期检查最近事件时间，超过阈值就强制重连 */
    private ScheduledFuture<?> silentDisconnectWatchdog;

    /** 是否已收到至少一个事件（用于避免新连接立即触发静默超时） */
    private volatile boolean hasReceivedFirstEvent = false;

    /** 看门狗检查间隔（秒） */
    private static final long WATCHDOG_INTERVAL_SECONDS = 60L;

    /** 静默断连默认阈值（秒）：30 分钟无事件就视为可疑 */
    private static final long DEFAULT_SILENT_THRESHOLD_SECONDS = 1800L;

    /** 旧事件过滤默认阈值（秒）：超过 30 秒的事件视为重连后回放 */
    private static final long DEFAULT_STALE_THRESHOLD_SECONDS = 30L;

    /** Bot's own open_id, fetched once from /open-apis/bot/v3/info and cached. */
    private volatile String botOpenId;

    /** Bot's display name (app_name), fetched alongside open_id. Used for name-based mention matching. */
    private volatile String botName;

    /** Serializes lazy bot-open-id fetches so concurrent group messages share one API roundtrip. */
    private final Object botOpenIdLock = new Object();

    /**
     * Last failure timestamp for {@code /open-apis/bot/v3/info}. While the call is in the
     * {@link #BOT_OPENID_FAILURE_BACKOFF_MS} negative-cache window, {@link #getBotOpenId()}
     * returns {@code null} fast so a Feishu outage doesn't trigger one synchronous retry
     * per inbound group message.
     */
    private volatile long botOpenIdLastFailureMs = 0L;

    /** Negative-cache window for {@link #getBotOpenId()} failures (60 s). */
    private static final long BOT_OPENID_FAILURE_BACKOFF_MS = 60_000L;

    /**
     * 群聊唤醒身份策略：
     * <ul>
     *   <li>{@code closed}（默认）：拉不到 bot 自身身份时丢弃群消息 —— 宁可漏回，也不在群里
     *       “不 @ 也回复”。可通过渠道配置 {@code mention_identity_policy=open} 临时回退。</li>
     *   <li>{@code open}：身份未知时放行（旧行为，仅用于排障）。</li>
     * </ul>
     */
    static final String MENTION_IDENTITY_POLICY_CLOSED = "closed";
    static final String MENTION_IDENTITY_POLICY_OPEN = "open";

    /** bot 身份未知告警的节流窗口：60s 内只 WARN 一次，避免群聊刷日志。 */
    private static final long IDENTITY_UNKNOWN_WARN_INTERVAL_MS = 60_000L;
    private volatile long lastIdentityUnknownWarnMs = 0L;

    /** SDK-backed uploader for image / file / audio / video parts. Nullable for legacy callers. */
    private final FeishuMediaUploader mediaUploader;

    /** Scrubs {@code /api/v1/files/generated/{id}} URLs into native attachments. Nullable for legacy callers. */
    private final GeneratedFileScrubber generatedFileScrubber;

    /** CardKit streaming-card manager. Nullable for legacy callers / tests. */
    private final FeishuStreamingCardManager streamingCardManager;

    /** Interactive-card dispatcher (approval cards etc.). Nullable for legacy callers / tests. */
    private final com.aiworker.channel.feishu.cards.FeishuCardDispatcher cardDispatcher;

    /**
     * Per-channel SDK {@code Client} factory — drives inbound resource
     * downloads via {@code client.im().v1().messageResource().get(...)}
     * instead of the legacy hand-rolled {@code HttpClient} path. Nullable
     * for legacy callers / tests, in which case the adapter falls back
     * to the raw HTTP path (still works, just bypasses retries / token
     * refresh / domain switching that the SDK handles).
     */
    private final FeishuClientFactory clientFactory;

    /**
     * Process-local cache that exposes downloaded inbound media via
     * {@code /api/v1/files/generated/{id}} so the conversation memory
     * and admin UI can render the file without holding a tenant token.
     * Nullable for legacy callers / tests.
     */
    private final com.aiworker.tool.document.GeneratedFileCache generatedFileCache;

    /**
     * STT service for transcribing inbound voice messages. Feishu, unlike
     * WeCom / DingTalk, does NOT include ASR text in the webhook payload —
     * its inbound audio carries only a {@code file_key}. So we download the
     * bytes (via {@link #downloadResource}) and run them through
     * {@link com.aiworker.stt.SttService} here, prepending the transcript as a
     * text {@link MessageContentPart} so the agent reasons over actual
     * content instead of the bare {@code "[音频]"} placeholder.
     *
     * <p>Nullable for legacy callers / tests — STT is skipped entirely when
     * absent, and the message still goes through as audio-only (degraded
     * but not broken).
     */
    private final com.aiworker.stt.SttService sttService;

    // ==================== Per-chat recent file cache ====================

    /**
     * Per-chat cache of recently downloaded file messages. When a file is
     * sent in a Feishu chat (even without @mention), it is downloaded and
     * cached here. When a follow-up text message arrives in the same chat,
     * the cached files are injected as content parts so the agent can see
     * and process them.
     */
    private static final long RECENT_FILE_TTL_MINUTES = 60;
    private static final int RECENT_FILE_MAX_PER_CHAT = 5;

    record RecentFileEntry(String fileName, String path, String fileUrl, String contentType) {}

    // Package-private for testing: seed the cache directly to verify injection paths.
    final Cache<String, List<RecentFileEntry>> recentFileCache = Caffeine.newBuilder()
            .expireAfterWrite(RECENT_FILE_TTL_MINUTES, TimeUnit.MINUTES)
            .maximumSize(200)
            .build();

    // Package-private for testing: redirect to a temp directory without touching real disk.
    // Used as the fallback upload root when no ChatUploadLocationResolver is wired
    // (e.g. direct-construction unit tests set this to a tmp dir).
    Path chatUploadsRoot = StorageLocations.resolve("chat-uploads");

    /**
     * Workspace/agent-aware upload-root resolver. Set by the production factory
     * (ChannelManager); null in unit tests, which override {@link #chatUploadsRoot}
     * instead. When non-null, attachment reads/writes resolve through it so files
     * land under the workspace base path; otherwise the legacy
     * {@link #chatUploadsRoot} field applies.
     */
    com.aiworker.workspace.core.service.ChatUploadLocationResolver chatUploadLocationResolver;

    /**
     * Ordered candidate upload roots for a conversation: workspace-scoped first
     * (when the resolver is wired), then the legacy field. Used by read/scan
     * paths so attachments written before the workspace-aware relocation are
     * still found.
     */
    private java.util.List<java.nio.file.Path> candidateChatUploadRoots(String conversationId) {
        java.util.List<java.nio.file.Path> roots = new java.util.ArrayList<>();
        if (chatUploadLocationResolver != null) {
            roots.addAll(chatUploadLocationResolver.resolveCandidateUploadRoots(conversationId));
        } else {
            roots.add(chatUploadsRoot);
        }
        return roots;
    }

    /**
     * Candidate conversation attachment directories: the sanitized segment under
     * each candidate root first, then — for backward compatibility with pre-fix
     * Linux uploads that used the raw id verbatim — the raw-id dir when legal on
     * this filesystem. Mirrors {@code ChatUploadLocationResolver
     * .resolveCandidateConversationDirs} for the resolver-less fallback path.
     */
    private java.util.List<java.nio.file.Path> candidateChatUploadDirs(String conversationId) {
        String safe = ChatUploadLocationResolver.sanitizeSegment(conversationId);
        java.util.Set<java.nio.file.Path> dirs = new java.util.LinkedHashSet<>();
        for (java.nio.file.Path root : candidateChatUploadRoots(conversationId)) {
            dirs.add(root.resolve(safe));
            if (!safe.equals(conversationId)) {
                try {
                    dirs.add(root.resolve(conversationId));
                } catch (java.nio.file.InvalidPathException ignore) {
                    // Raw id illegal on this filesystem (e.g. ':' on Windows).
                }
            }
        }
        return new java.util.ArrayList<>(dirs);
    }

    public FeishuChannelAdapter(ChannelEntity channelEntity,
                                ChannelMessageRouter messageRouter,
                                ObjectMapper objectMapper) {
        this(channelEntity, messageRouter, objectMapper, null, null, null, null, null, null, null);
    }

    public FeishuChannelAdapter(ChannelEntity channelEntity,
                                ChannelMessageRouter messageRouter,
                                ObjectMapper objectMapper,
                                FeishuMediaUploader mediaUploader,
                                GeneratedFileScrubber generatedFileScrubber) {
        this(channelEntity, messageRouter, objectMapper, mediaUploader, generatedFileScrubber,
                null, null, null, null, null);
    }

    public FeishuChannelAdapter(ChannelEntity channelEntity,
                                ChannelMessageRouter messageRouter,
                                ObjectMapper objectMapper,
                                FeishuMediaUploader mediaUploader,
                                GeneratedFileScrubber generatedFileScrubber,
                                FeishuStreamingCardManager streamingCardManager) {
        this(channelEntity, messageRouter, objectMapper, mediaUploader,
                generatedFileScrubber, streamingCardManager, null, null, null, null);
    }

    public FeishuChannelAdapter(ChannelEntity channelEntity,
                                ChannelMessageRouter messageRouter,
                                ObjectMapper objectMapper,
                                FeishuMediaUploader mediaUploader,
                                GeneratedFileScrubber generatedFileScrubber,
                                FeishuStreamingCardManager streamingCardManager,
                                com.aiworker.channel.feishu.cards.FeishuCardDispatcher cardDispatcher) {
        this(channelEntity, messageRouter, objectMapper, mediaUploader,
                generatedFileScrubber, streamingCardManager, cardDispatcher, null, null, null);
    }

    public FeishuChannelAdapter(ChannelEntity channelEntity,
                                ChannelMessageRouter messageRouter,
                                ObjectMapper objectMapper,
                                FeishuMediaUploader mediaUploader,
                                GeneratedFileScrubber generatedFileScrubber,
                                FeishuStreamingCardManager streamingCardManager,
                                com.aiworker.channel.feishu.cards.FeishuCardDispatcher cardDispatcher,
                                FeishuClientFactory clientFactory,
                                com.aiworker.tool.document.GeneratedFileCache generatedFileCache) {
        this(channelEntity, messageRouter, objectMapper, mediaUploader,
                generatedFileScrubber, streamingCardManager, cardDispatcher,
                clientFactory, generatedFileCache, null);
    }

    public FeishuChannelAdapter(ChannelEntity channelEntity,
                                ChannelMessageRouter messageRouter,
                                ObjectMapper objectMapper,
                                FeishuMediaUploader mediaUploader,
                                GeneratedFileScrubber generatedFileScrubber,
                                FeishuStreamingCardManager streamingCardManager,
                                com.aiworker.channel.feishu.cards.FeishuCardDispatcher cardDispatcher,
                                FeishuClientFactory clientFactory,
                                com.aiworker.tool.document.GeneratedFileCache generatedFileCache,
                                com.aiworker.stt.SttService sttService) {
        this(channelEntity, messageRouter, objectMapper, mediaUploader,
                generatedFileScrubber, streamingCardManager, cardDispatcher,
                clientFactory, generatedFileCache, sttService, null);
    }

    /**
     * Full constructor used by the production factory (ChannelManager). The
     * trailing {@code chatUploadLocationResolver} enables workspace/agent-aware
     * attachment storage; {@code null} (or a shorter overload) keeps the legacy
     * {@code data/chat-uploads} behaviour.
     */
    public FeishuChannelAdapter(ChannelEntity channelEntity,
                                ChannelMessageRouter messageRouter,
                                ObjectMapper objectMapper,
                                FeishuMediaUploader mediaUploader,
                                GeneratedFileScrubber generatedFileScrubber,
                                FeishuStreamingCardManager streamingCardManager,
                                com.aiworker.channel.feishu.cards.FeishuCardDispatcher cardDispatcher,
                                FeishuClientFactory clientFactory,
                                com.aiworker.tool.document.GeneratedFileCache generatedFileCache,
                                com.aiworker.stt.SttService sttService,
                                com.aiworker.workspace.core.service.ChatUploadLocationResolver chatUploadLocationResolver) {
        super(channelEntity, messageRouter, objectMapper);
        this.mediaUploader = mediaUploader;
        this.generatedFileScrubber = generatedFileScrubber;
        this.streamingCardManager = streamingCardManager;
        this.cardDispatcher = cardDispatcher;
        this.clientFactory = clientFactory;
        this.generatedFileCache = generatedFileCache;
        this.sttService = sttService;
        this.chatUploadLocationResolver = chatUploadLocationResolver;
        // Feishu WebSocket reconnect: 2s→4s→8s→16s→30s, infinite retry
        this.backoff = new ExponentialBackoff(2000, 30000, 2.0, -1);
    }

    // ==================== 生命周期 ====================

    @Override
    protected void doStart() {
        String appId = getConfigString("app_id");
        String appSecret = getConfigString("app_secret");

        if (appId == null || appSecret == null) {
            throw new IllegalStateException("Feishu channel requires app_id and app_secret in configJson");
        }

        // HttpClient 两种模式都需要（发送消息、下载媒体、联系人 API）
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(FEISHU_CONNECT_TIMEOUT)
                .build();

        // 出站统一排队 + 令牌桶限流，避免突发把飞书频控打爆
        this.sendQueue = new FeishuSendQueue(
                channelEntity.getId(),
                getConfigLong("send_qps", 45L),
                (int) getConfigLong("send_workers", 2L),
                (int) getConfigLong("send_queue_capacity", 200L));

        int maxInbound = (int) Math.max(1L,
                getConfigLong("inbound_max_concurrent", DEFAULT_INBOUND_MAX_CONCURRENT));
        initInboundWorkers(maxInbound);

        // 获取初始 tenant_access_token
        refreshTenantAccessToken();

        // 定时刷新 Token：过期前 5 分钟自动刷新
        scheduleTokenRefresh();

        // Prefetch the bot's own open_id once the token is valid so the first
        // require_mention check on the WebSocket dispatch thread doesn't pay
        // the 5 s API latency. Failure is non-fatal; the identity policy decides
        // whether group messages fall back to "drop" (default) or "allow".
        String startupBotId = getBotOpenId();
        if (startupBotId == null) {
            log.warn("[feishu] Bot identity unavailable at startup; group messages will be {} until it recovers",
                    mentionIdentityFailClosed() ? "dropped (mention_identity_policy=closed)"
                            : "allowed (mention_identity_policy=open)");
        }
        if (!getConfigBoolean("require_mention", true)) {
            log.warn("[feishu] require_mention=false for this channel: group messages are processed without @mention");
        }

        String connectionMode = getConfigString("connection_mode", "websocket");
        if ("websocket".equals(connectionMode)) {
            startWebSocket(appId, appSecret);
        } else {
            // webhook 模式下 encrypt_key 必须配置，否则 fail-fast 拒绝启动；
            // 没有加密密钥 + 无签名校验 = 任何人可伪造 webhook 请求触发 agent 消息
            String encryptKey = getConfigString("encrypt_key", null);
            if (encryptKey == null || encryptKey.isBlank()) {
                throw new IllegalStateException(
                        "Feishu channel in webhook mode requires encrypt_key in configJson " +
                        "(fail-closed to prevent unauthenticated webhook abuse). " +
                        "Configure encrypt_key on the Feishu Event Subscriptions page and mirror " +
                        "it in this channel's configJson, or switch connection_mode to websocket.");
            }
            log.info("[feishu] Webhook mode (encrypt_key configured), waiting for callbacks at /api/v1/channels/webhook/feishu");
        }

        log.info("[feishu] Feishu channel initialized: appId={}, mode={}, domain={}",
                appId, connectionMode, getConfigString("domain", "feishu"));
    }

    @Override
    protected void doStop() {
        // 取消定时 Token 刷新
        if (tokenRefreshFuture != null) {
            tokenRefreshFuture.cancel(false);
            tokenRefreshFuture = null;
        }

        // 关闭 WebSocket
        stopWebSocket();

        // 先停发送队列（排水后再断开 httpClient），避免在途发送读到 null 客户端
        FeishuSendQueue queue = this.sendQueue;
        this.sendQueue = null;
        if (queue != null) {
            queue.close();
        }

        shutdownInboundWorkers();

        this.httpClient = null;
        this.tenantAccessToken = null;
        this.tokenExpireTime = 0L;
        this.tokenLastFailureMs = 0L;
        // Reset bot-open-id state under the same lock getBotOpenId uses, so a
        // dispatch thread mid-fetch sees a consistent (cleared) view rather than
        // a torn write that could re-cache a stale id.
        synchronized (botOpenIdLock) {
            this.botOpenId = null;
            this.botName = null;
            this.botOpenIdLastFailureMs = 0L;
        }
        this.chatBotAliases.clear();
        this.mentionTracker.clear();
        this.quotedMessageCache.clear();
        log.info("[feishu] Feishu channel stopped");
    }

    @Override
    protected void doReconnect() {
        String appId = getConfigString("app_id");
        String appSecret = getConfigString("app_secret");
        String connectionMode = getConfigString("connection_mode", "websocket");

        // 重新建立 HTTP 客户端
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(FEISHU_CONNECT_TIMEOUT)
                .build();

        try {
            refreshTenantAccessToken();
        } catch (Exception e) {
            log.warn("[feishu] Token refresh during reconnect failed: {}", e.getMessage());
        }

        // Re-prefetch bot open_id after reconnect: same dispatch-thread latency
        // concern as doStart, plus picks up a rotated app identity if any.
        getBotOpenId();

        if ("websocket".equals(connectionMode)) {
            log.info("[feishu] Reconnecting WebSocket...");
            stopWebSocket();
            // 同步连接：在当前重连线程中直接阻塞调用 start()
            // 连接成功 start() 会一直阻塞（不会返回到这里）
            // 连接失败 start() 抛异常，由 AbstractChannelAdapter.scheduleReconnect 捕获并触发 onReconnectFailed
            startWebSocketSync(appId, appSecret);
        }

        log.info("[feishu] Reconnect completed for: {}", channelEntity.getName());
    }

    // ==================== WebSocket 长连接 ====================

    /**
     * 创建 WebSocket 客户端实例（不启动连接）
     */
    private com.lark.oapi.ws.Client createWsClient(String appId, String appSecret) {
        EventDispatcher eventDispatcher = EventDispatcher.newBuilder("", "")
                .onP2MessageReceiveV1(new ImService.P2MessageReceiveV1Handler() {
                    @Override
                    public void handle(P2MessageReceiveV1 event) throws Exception {
                        if (!running.get()) return;

                        // 检查 app_id 匹配（防止多实例事件错路由）
                        if (event.getHeader() != null && event.getHeader().getAppId() != null
                                && !event.getHeader().getAppId().equals(appId)) {
                            log.debug("[feishu] Dropping misrouted event, app_id={} (expected {})",
                                    event.getHeader().getAppId(), appId);
                            return;
                        }

                        try {
                            dispatchInbound(() -> handleWebSocketEvent(event));
                        } catch (Exception e) {
                            log.error("[feishu] Failed to handle WebSocket event: {}", e.getMessage(), e);
                        }
                    }
                })
                // Silently ignore all other IM events to avoid HandlerNotFoundException.
                // When the SDK receives an event without a registered handler, it throws
                // HandlerNotFoundException → SDK catches it and sends a 500 response →
                // the Feishu server may close the WebSocket connection. The exception is
                // swallowed inside the SDK so it never appears in application logs.
                .onP2MessageReactionCreatedV1(new ImService.P2MessageReactionCreatedV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2MessageReactionCreatedV1 event) {}
                })
                .onP2MessageReactionDeletedV1(new ImService.P2MessageReactionDeletedV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2MessageReactionDeletedV1 event) {}
                })
                .onP2MessageReadV1(new ImService.P2MessageReadV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2MessageReadV1 event) {}
                })
                .onP2MessageRecalledV1(new ImService.P2MessageRecalledV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2MessageRecalledV1 event) {}
                })
                .onP2ChatMemberBotAddedV1(new ImService.P2ChatMemberBotAddedV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2ChatMemberBotAddedV1 event) {}
                })
                .onP2ChatMemberBotDeletedV1(new ImService.P2ChatMemberBotDeletedV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2ChatMemberBotDeletedV1 event) {}
                })
                .onP2ChatMemberUserAddedV1(new ImService.P2ChatMemberUserAddedV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2ChatMemberUserAddedV1 event) {}
                })
                .onP2ChatMemberUserDeletedV1(new ImService.P2ChatMemberUserDeletedV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2ChatMemberUserDeletedV1 event) {}
                })
                .onP2ChatMemberUserWithdrawnV1(new ImService.P2ChatMemberUserWithdrawnV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2ChatMemberUserWithdrawnV1 event) {}
                })
                .onP2ChatUpdatedV1(new ImService.P2ChatUpdatedV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2ChatUpdatedV1 event) {}
                })
                .onP2ChatDisbandedV1(new ImService.P2ChatDisbandedV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2ChatDisbandedV1 event) {}
                })
                .onP2ChatAccessEventBotP2pChatEnteredV1(new ImService.P2ChatAccessEventBotP2pChatEnteredV1Handler() {
                    @Override
                    public void handle(com.lark.oapi.service.im.v1.model.P2ChatAccessEventBotP2pChatEnteredV1 event) {}
                })
                // Interactive card button clicks (Schema 2.0) — routed through cardDispatcher.
                // The returned P2CardActionTriggerResponse is how Schema-2.0
                // cards update in-place; PATCH /im/v1/messages/{id} is a
                // silent no-op for V2 cards and must not be used.
                .onP2CardActionTrigger(new com.lark.oapi.event.cardcallback.P2CardActionTriggerHandler() {
                    @Override
                    public com.lark.oapi.event.cardcallback.model.P2CardActionTriggerResponse handle(
                            com.lark.oapi.event.cardcallback.model.P2CardActionTrigger event) {
                        if (!running.get()) return null;
                        try {
                            return handleCardActionTrigger(event);
                        } catch (Exception e) {
                            log.error("[feishu] Failed to handle card action: {}", e.getMessage(), e);
                            return null;
                        }
                    }
                })
                .build();

        return new com.lark.oapi.ws.Client.Builder(appId, appSecret)
                .eventHandler(eventDispatcher)
                .autoReconnect(false)  // 由我们的 ExponentialBackoff 控制重连，不用 SDK 内置重连
                .domain(com.aiworker.channel.config.ChannelApiUrls.feishu(
                        getConfigString("domain", "feishu")))
                .build();
    }

    /**
     * 启动 WebSocket 长连接（异步，用于 doStart 首次启动）
     * 在守护线程中运行，避免阻塞主线程。连接失败时触发 onDisconnected → 退避重连
     */
    private void startWebSocket(String appId, String appSecret) {
        wsClient = createWsClient(appId, appSecret);

        wsThread = new Thread(() -> {
            try {
                log.info("[feishu] WebSocket connecting (long connection)...");
                wsClient.start();
                // start() blocks until disconnect; if it returns normally, it means disconnected
                if (running.get()) {
                    onDisconnected("WebSocket connection ended");
                }
            } catch (Exception e) {
                log.error("[feishu] WebSocket error: {}", e.getMessage(), e);
                if (running.get()) {
                    onDisconnected("WebSocket error: " + e.getMessage());
                }
            }
        }, "feishu-ws-" + channelEntity.getId());
        wsThread.setDaemon(true);
        wsThread.start();

        startSilentDisconnectWatchdog();
    }

    /**
     * 启动静默断连看门狗。
     * <p>
     * SDK 内部有 ping/pong 心跳，正常情况下连接断开会触发 start() 返回 → onDisconnected。
     * 但少数场景 TCP 层认为连接还在但事件不再流入（NAT 超时、半开连接、对端 hang 死），
     * SDK 也察觉不到。看门狗每 60s 检查一次「最近事件时间」，超过阈值就强制重连。
     * <p>
     * 静默判定有两个前置条件：
     * 1. 已经收到过至少一个事件（避免新连接立即触发误报）
     * 2. silent_disconnect_threshold_seconds &gt; 0（设为 0 可禁用看门狗）
     * <p>
     * 默认阈值 30 分钟。安静的渠道（一天没几条消息）建议调大到 1-2 小时；
     * 高频渠道可以调小到 5-10 分钟以更快发现问题。
     */
    private void startSilentDisconnectWatchdog() {
        long thresholdSec = getConfigLong("silent_disconnect_threshold_seconds",
                DEFAULT_SILENT_THRESHOLD_SECONDS);
        if (thresholdSec <= 0) {
            log.debug("[feishu] Silent disconnect watchdog disabled (threshold=0)");
            return;
        }
        long thresholdMs = thresholdSec * 1000L;

        cancelSilentDisconnectWatchdog();
        silentDisconnectWatchdog = ensureReconnectScheduler().scheduleAtFixedRate(() -> {
            if (!running.get() || wsClient == null) return;
            if (!hasReceivedFirstEvent) return; // 没收到首个事件前不算静默

            long silentMs = System.currentTimeMillis() - lastEventTimeMs.get();
            if (silentMs > thresholdMs) {
                log.warn("[feishu] Silent WebSocket detected: no events for {}s (threshold {}s), forcing reconnect",
                        silentMs / 1000, thresholdSec);
                onDisconnected("silent disconnect: no events for " + (silentMs / 1000) + "s");
            }
        }, WATCHDOG_INTERVAL_SECONDS, WATCHDOG_INTERVAL_SECONDS, TimeUnit.SECONDS);
        log.info("[feishu] Silent disconnect watchdog started (threshold {}s, check every {}s)",
                thresholdSec, WATCHDOG_INTERVAL_SECONDS);
    }

    private void cancelSilentDisconnectWatchdog() {
        if (silentDisconnectWatchdog != null) {
            silentDisconnectWatchdog.cancel(false);
            silentDisconnectWatchdog = null;
        }
    }

    /**
     * 启动 WebSocket 长连接（同步，用于 doReconnect 重连线程）
     * 在当前线程中阻塞调用 start()：
     * - 连接成功后 start() 会一直阻塞（收消息），不会返回
     * - 连接失败 start() 抛异常，由 scheduleReconnect 的 catch 捕获 → onReconnectFailed → 退避递增
     */
    private void startWebSocketSync(String appId, String appSecret) {
        wsClient = createWsClient(appId, appSecret);
        log.info("[feishu] WebSocket connecting (long connection)...");
        // 看门狗必须在 start() 之前启动，否则 start() 阻塞后这一行永远到不了，
        // 一旦断连后重连这条路径，watchdog 就再也不会被恢复
        startSilentDisconnectWatchdog();
        // RECONNECT-FIX：wsClient.start() 在连接维持时会一直阻塞（不返回），
        // 而把状态置回 CONNECTED 的 onReconnectSuccess() 只在 doReconnect() 返回后调用，
        // 因此此前重连成功（连接维持）时状态永远停在 RECONNECTING —— 表现为
        // "机器人其实能收发消息，但渠道管理里一直显示重连中"。
        // 这里在进入阻塞连接前乐观置为 CONNECTED；若 start() 真的失败/被对端关闭而返回，
        // 下方 reconnectFailureIfRunning 会抛异常 → onReconnectFailed → 重新置回 RECONNECTING。
        connectionState.set(ConnectionState.CONNECTED);
        lastError = null;
        touchActivity();
        wsClient.start(); // 阻塞：连接维持则永驻；连接被对端关闭/握手失败则正常返回

        // BUGFIX：同步恢复路径此前吞掉了 start() 的返回——连接其实已经结束
        // （飞书服务端主动关闭、握手后被丢弃），但外层仍执行 onReconnectSuccess，
        // 把渠道误标为 CONNECTED / healthy，且永远不会再重连，表现为"连上却收不到任何消息"。
        // 这里与异步路径 startWebSocket 的语义对齐：start() 返回且渠道仍在运行 = 未能维持连接，
        // 抛异常让上层走 onReconnectFailed → 退避递增调度下次重连 → 状态保持 RECONNECTING。
        // 若连接真正维持，start() 一直阻塞在此处，永远不会执行到这里，也不触发 onReconnectSuccess。
        RuntimeException failure = reconnectFailureIfRunning(running.get());
        if (failure != null) {
            // 清理失败连接的内部状态与 pingLoop 线程，避免泄漏和"conn is null"重复告警。
            stopWebSocket();
            throw failure;
        }
    }

    /**
     * Public for testing: 判定 start() 返回是否代表"未能维持连接"。
     * WebSocket start() 在连接被对端关闭或握手失败时会<i>正常返回</i>（非异常）；
     * 只有当渠道仍处于运行状态时，该返回才表示需要重连。
     * 若渠道已被显式 stop（running=false），返回是清理流程的一部分，不应触发重连，返回 null。
     *
     * @param running 渠道是否仍在运行
     * @return running 时返回待抛出的断开异常；已停止时返回 null
     */
    public static IllegalStateException reconnectFailureIfRunning(boolean running) {
        return running
                ? new IllegalStateException("WebSocket connection ended during reconnect")
                : null;
    }

    /**
     * 关闭 WebSocket 连接。
     * <p>
     * 必须主动关闭底层 WebSocket 连接并触发 SDK 的内部清理（停止 pingLoop、
     * 释放 ExecutorService）。仅置空引用会导致旧连接的 pingLoop 和线程池
     * 持续运行，造成文件描述符和线程泄漏，最终使新连接无法建立。
     * <p>
     * SDK 2.7.0 起暴露了 public {@code close()} 入口，内部调用 protected
     * {@code disconnect()} 完成 {@code conn.close(1000) → executor.shutdown() →
     * 字段清零} 的全套清理。直接调用即可，无需反射。
     */
    private void stopWebSocket() {
        cancelSilentDisconnectWatchdog();
        hasReceivedFirstEvent = false;
        if (wsThread != null) {
            wsThread.interrupt();
            wsThread = null;
        }
        if (wsClient != null) {
            try {
                wsClient.close();
            } catch (Exception e) {
                log.warn("[feishu] WebSocket close failed: {}", e.getMessage());
            }
        }
        wsClient = null;
    }

    /** 启动入站工作池；包可见以便单测在不发起网络连接的情况下验证投递语义。 */
    void initInboundWorkers(int maxConcurrent) {
        int effective = Math.max(1, maxConcurrent);
        this.inboundPermits = new java.util.concurrent.Semaphore(effective);
        this.inboundExecutor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        this.reactionExecutor = new java.util.concurrent.ThreadPoolExecutor(
                1, 2, 60L, TimeUnit.SECONDS,
                new java.util.concurrent.ArrayBlockingQueue<>(500),
                r -> {
                    Thread t = new Thread(r, "feishu-reaction-" + channelEntity.getId());
                    t.setDaemon(true);
                    return t;
                },
                new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());
        log.info("[feishu] Inbound worker pool started: channel={}, max-concurrent={}",
                channelEntity.getId(), effective);
    }

    void shutdownInboundWorkers() {
        java.util.concurrent.ExecutorService inbound = this.inboundExecutor;
        this.inboundExecutor = null;
        this.inboundPermits = null;
        if (inbound != null) {
            inbound.shutdownNow();
        }
        java.util.concurrent.ThreadPoolExecutor reactions = this.reactionExecutor;
        this.reactionExecutor = null;
        if (reactions != null) {
            reactions.shutdownNow();
        }
    }

    /**
     * 把入站事件投递到工作池，让 SDK 事件线程立即返回。
     *
     * <p>并发上限由 {@code inbound_max_concurrent} 控制（默认 64）。拿不到
     * permit 时最多等 200ms；仍拿不到就回退到调用线程执行 —— 对平台形成
     * 背压而不是丢消息。渠道停止（executor 为空）时同样内联执行。
     */
    void dispatchInbound(Runnable task) {
        java.util.concurrent.ExecutorService executor = this.inboundExecutor;
        java.util.concurrent.Semaphore permits = this.inboundPermits;
        if (executor == null || permits == null) {
            task.run();
            return;
        }
        boolean acquired;
        try {
            acquired = permits.tryAcquire(INBOUND_PERMIT_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            acquired = false;
        }
        if (!acquired) {
            log.warn("[feishu] Inbound pool saturated (channel={}); running event inline to apply backpressure",
                    channelEntity.getId());
            task.run();
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    task.run();
                } finally {
                    permits.release();
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            permits.release();
            log.debug("[feishu] Inbound executor stopped; running event inline");
            task.run();
        }
    }

    /**
     * 卡片回调 / 审批恢复等“非消息入站”工作的异步入口。
     *
     * <p>平台回调只给 3 秒窗口，无法在这个窗口里跑完 DB 状态流转；回调
     * handler 把慢动作（resolve、重放、补发文本）交给这里执行，自己立刻
     * 返回 ack。复用入站虚拟线程池但不占用 permit —— 卡片点击不应和
     * 消息处理抢同一个并发额度，也不允许在池满时回退到平台回调线程。
     */
    public void runAsync(Runnable task) {
        java.util.concurrent.ExecutorService executor = this.inboundExecutor;
        if (executor == null) {
            task.run();
            return;
        }
        try {
            executor.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            log.debug("[feishu] Inbound executor stopped; running card action inline");
            task.run();
        }
    }

    /**
     * 处理 WebSocket 事件：从 P2MessageReceiveV1 提取字段，调用统一入口
     */
    private void handleWebSocketEvent(P2MessageReceiveV1 event) {
        var eventBody = event.getEvent();
        if (eventBody == null || eventBody.getMessage() == null) {
            return;
        }

        var message = eventBody.getMessage();
        var sender = eventBody.getSender();

        // 任何事件到达都更新活跃时间戳，看门狗用它判断是否静默断连
        touchActivity();
        hasReceivedFirstEvent = true;

        // 收到真实事件 = 连接确实验证存活。若此前处于 RECONNECTING（重连后首条事件），
        // 在此确认置为 CONNECTED 并重置退避计数器，避免状态长时间卡在 RECONNECTING。
        if (connectionState.get() != ConnectionState.CONNECTED) {
            connectionState.set(ConnectionState.CONNECTED);
            backoff.reset();
            lastError = null;
        }

        // 旧事件过滤：SDK 在重连后可能回放历史事件，按 message.create_time 过滤
        // 远超 stale 阈值的消息（典型场景：连接断了 5 分钟后恢复，5 分钟前的消息再处理一次没意义）
        long staleThresholdMs = getConfigLong("stale_event_threshold_seconds",
                DEFAULT_STALE_THRESHOLD_SECONDS) * 1000L;
        if (staleThresholdMs > 0 && message.getCreateTime() != null) {
            try {
                long msgCreateTimeMs = Long.parseLong(message.getCreateTime());
                long ageMs = System.currentTimeMillis() - msgCreateTimeMs;
                if (ageMs > staleThresholdMs) {
                    log.info("[feishu] Dropping stale event: messageId={}, age={}s (threshold {}s)",
                            message.getMessageId(), ageMs / 1000, staleThresholdMs / 1000);
                    return;
                }
            } catch (NumberFormatException ignored) {
                // create_time 不是合法的毫秒数，跳过过滤而不是误丢
            }
        }

        String messageId = message.getMessageId();
        String messageType = message.getMessageType();
        String contentStr = message.getContent();
        String chatId = message.getChatId();
        String chatType = message.getChatType();
        String parentId = message.getParentId();
        String threadId = message.getThreadId();

        String senderOpenId = null;
        if (sender != null && sender.getSenderId() != null) {
            senderOpenId = sender.getSenderId().getOpenId();
        }

        // 自身消息回环过滤：飞书偶发把机器人自己的消息再投递回来，
        // 若不拦截，配合 @ 判定会形成自问自答。
        if (senderOpenId != null && senderOpenId.equals(getBotOpenId())) {
            log.info("[feishu] Dropping self-originated message: messageId={}", messageId);
            return;
        }

        com.lark.oapi.service.im.v1.model.MentionEvent[] mentions = message.getMentions();
        if (mentions != null && mentions.length > 0) {
            log.info("[feishu] mentions raw: messageId={}, content={}, mentions={}",
                    messageId, contentStr, java.util.Arrays.stream(mentions)
                            .map(m -> String.valueOf(m) + "{key=" + m.getKey() + ", name=" + m.getName() + "}")
                            .toList());
        }
        boolean isBotMentioned = detectBotMentionWithLearning(mentions, chatId, messageId);
        handleFeishuMessage(messageId, messageType, contentStr, chatId, chatType, senderOpenId, parentId, threadId,
                isBotMentioned, FeishuMentionNames.fromSdk(mentions), event);
    }

    // ==================== @提及检测 ====================

    /**
     * 判断本次事件是否 @ 了 bot，并机会性地学习"群内 bot 别名"。
     *
     * <p>飞书 SDK 在群内对同一条 @bot 的消息会双投递两个事件，两次的 mentions 数据形态不同：
     * <ul>
     *   <li>一份带 bot 的<em>全局身份</em>（与 {@code /open-apis/bot/v3/info} 返回的 openId / app_name 一致）；</li>
     *   <li>一份带 bot 的<em>群内别名</em>（用户给 bot 起的 chat-scope 名，openId 也是另一套）。</li>
     * </ul>
     * 重启后第一条消息能命中"全局身份"那一份直接匹配；后续消息往往只来一份"群内别名"。
     * 本方法在双投递可见时把两份的所有标识聚合到 {@link #chatBotAliases}，后续单事件投递就能命中缓存放行。
     *
     * <p>识别顺序：
     * <ol>
     *   <li>直接匹配 {@code /bot/v3/info} 拿到的 botOpenId / botName；</li>
     *   <li>查 {@link #chatBotAliases} 缓存里学到的群内别名；</li>
     *   <li>双投递推断：同一 messageId 之前的事件已被识别 → 本事件的 mentions 也是 bot 的别名。</li>
     * </ol>
     */
    private boolean detectBotMentionWithLearning(com.lark.oapi.service.im.v1.model.MentionEvent[] mentions,
                                                 String chatId, String messageId) {
        return detectBotMentionWithLearning(mentions, chatId, messageId, getBotOpenId(), botName);
    }

    /** Package-private for testing: 纯有状态核心，bot 身份由调用方显式传入（避免触发 /bot/v3/info HTTP）。 */
    boolean detectBotMentionWithLearning(com.lark.oapi.service.im.v1.model.MentionEvent[] mentions,
                                         String chatId, String messageId,
                                         String botOpenId, String botName) {
        if (mentions == null || mentions.length == 0) {
            return false;
        }

        cleanupMentionTracker();

        // 把本次事件看到的所有标识累积到 per-messageId tracker —— 即使本次匹配不上，
        // 后到的事件如果匹配成功，learnFromTrack 会把它们一起 cache。
        MentionTrack track = null;
        if (messageId != null) {
            track = mentionTracker.computeIfAbsent(messageId, k -> new MentionTrack());
            // Only single-mention deliveries are unambiguous bot identities. A
            // multi-mention delivery (e.g. @bot @alice) mixes the bot with
            // co-mentioned humans that must NOT be learned as aliases; Feishu's
            // dual-delivery alias form is itself a single mention, so this is safe.
            if (mentions.length == 1) {
                collectMentionIdentifiers(mentions, track.seenIds);
            }
        }

        MentionMatch direct = matchEventMentions(mentions, botOpenId, botName);

        // 1. ID 命中：可信，可学习群内别名
        if (direct == MentionMatch.ID) {
            learnFromTrack(chatId, track);
            if (track != null) {
                track.matched = true;
                track.source = MentionMatch.ID;
            }
            return true;
        }

        // 2. 群内已学习别名命中（缓存里只有 ID）
        if (chatId != null) {
            Set<String> learned = chatBotAliases.get(chatId);
            if (learned != null && mentionMatchesAnyAlias(mentions, learned)) {
                log.info("[feishu] @bot matched via learned chat alias: chatId={}, messageId={}", chatId, messageId);
                learnFromTrack(chatId, track);
                if (track != null) {
                    track.matched = true;
                    track.source = MentionMatch.ID;
                }
                return true;
            }
        }

        // 3. 双投递学习：同 messageId 的另一次投递已被识别 → 本事件 mentions 是 bot 别名
        if (track != null && track.matched) {
            log.info("[feishu] @bot inferred via dual-delivery learning: chatId={}, messageId={}", chatId, messageId);
            learnFromTrack(chatId, track);
            track.source = MentionMatch.ID;
            return true;
        }

        // 4. 姓名兜底：仅单 mention 成立；不写缓存、不置 matched，
        //    避免"@同名真人"被永久学成 bot，导致后续不 @ 也回复。
        if (direct == MentionMatch.NAME) {
            if (track != null) track.source = MentionMatch.NAME;
            log.info("[feishu] @bot matched by name fallback (not learned): chatId={}, messageId={}, name={}",
                    chatId, messageId, botName);
            return true;
        }

        return false;
    }

    private void learnFromTrack(String chatId, MentionTrack track) {
        if (chatId == null || track == null || track.seenIds.isEmpty()) return;
        Set<String> aliases = chatBotAliases.computeIfAbsent(chatId, k -> ConcurrentHashMap.newKeySet());
        if (aliases.size() >= CHAT_ALIAS_MAX) return;
        int before = aliases.size();
        aliases.addAll(track.seenIds);
        int added = aliases.size() - before;
        if (added > 0) {
            log.info("[feishu] Learned {} new bot alias(es) for chat={} (cache size={})",
                    added, chatId, aliases.size());
        }
    }

    private void cleanupMentionTracker() {
        evictStaleTracks(mentionTracker, System.currentTimeMillis(), MENTION_TRACK_TTL_MS);
    }

    /** Package-private for testing: 按 TTL 淘汰 mention tracker 中的过期项（{@code nowMs} 显式传入便于测试）。 */
    static void evictStaleTracks(Map<String, MentionTrack> tracker, long nowMs, long ttlMs) {
        long cutoff = nowMs - ttlMs;
        tracker.entrySet().removeIf(e -> e.getValue().createdAtMs < cutoff);
    }

    private boolean isBotMentionedInWebhookMessage(Map<String, Object> message, String chatId) {
        Object mentionsObj = message.get("mentions");
        if (!(mentionsObj instanceof List<?> list)) return false;
        Set<String> learned = chatId != null ? chatBotAliases.get(chatId) : null;
        return webhookMentionsMatchBot(list, getBotOpenId(), botName, learned);
    }

    /** 命中来源：ID 命中、姓名兜底、未命中。姓名命中只放行当前消息，不写入别名缓存。 */
    enum MentionMatch { NONE, ID, NAME }

    /**
     * Package-private for testing: 解析 SDK mentions 与 bot 的命中方式。
     *
     * <p>优先级：先按 {@code openId / unionId / userId} 命中（可信）；
     * 只有在**单 mention** 时才允许姓名兜底 —— 多 mention 里出现同名真人不应唤醒 bot。
     */
    static MentionMatch matchEventMentions(com.lark.oapi.service.im.v1.model.MentionEvent[] mentions,
                                           String botOpenId, String botName) {
        if (mentions == null || mentions.length == 0) return MentionMatch.NONE;
        for (var mention : mentions) {
            var id = mention.getId();
            if (id != null && botOpenId != null) {
                if (botOpenId.equals(id.getOpenId())
                        || botOpenId.equals(id.getUnionId())
                        || botOpenId.equals(id.getUserId())) {
                    return MentionMatch.ID;
                }
            }
        }
        if (mentions.length == 1 && botName != null && !botName.isBlank()
                && botName.equals(mentions[0].getName())) {
            return MentionMatch.NAME;
        }
        return MentionMatch.NONE;
    }

    /** Package-private for testing: 判断 SDK mentions 数组中是否包含指定 bot。 */
    static boolean eventMentionsContainBot(com.lark.oapi.service.im.v1.model.MentionEvent[] mentions,
                                           String botOpenId, String botName) {
        return matchEventMentions(mentions, botOpenId, botName) != MentionMatch.NONE;
    }

    /**
     * Package-private for testing: 把 mentions 中每个非空 openId / unionId / userId 灌入 sink。
     * <p>姓名不入缓存：否则「@同名真人」会把该人的 ID 永久学成 bot 别名。
     */
    static void collectMentionIdentifiers(com.lark.oapi.service.im.v1.model.MentionEvent[] mentions,
                                          Set<String> sink) {
        if (mentions == null || sink == null) return;
        for (var mention : mentions) {
            var id = mention.getId();
            if (id != null) {
                if (id.getOpenId() != null) sink.add(id.getOpenId());
                if (id.getUnionId() != null) sink.add(id.getUnionId());
                if (id.getUserId() != null) sink.add(id.getUserId());
            }
        }
    }

    /** Package-private for testing: mentions 中是否有任意 openId / unionId / userId / name 命中 aliases 集合。 */
    static boolean mentionMatchesAnyAlias(com.lark.oapi.service.im.v1.model.MentionEvent[] mentions,
                                          Set<String> aliases) {
        if (mentions == null || mentions.length == 0 || aliases == null || aliases.isEmpty()) return false;
        for (var mention : mentions) {
            var id = mention.getId();
            if (id != null) {
                if (id.getOpenId() != null && aliases.contains(id.getOpenId())) return true;
                if (id.getUnionId() != null && aliases.contains(id.getUnionId())) return true;
                if (id.getUserId() != null && aliases.contains(id.getUserId())) return true;
            }
            if (mention.getName() != null && aliases.contains(mention.getName())) return true;
        }
        return false;
    }

    /** Package-private for testing: 判断 Webhook mentions 列表中是否包含指定 open_id */
    static boolean webhookMentionsContainBot(List<?> mentions, String botOpenId) {
        return webhookMentionsMatchBot(mentions, botOpenId, null, null);
    }

    /**
     * Package-private for testing: Webhook mentions 与 SDK 分支对齐的匹配器 ——
     * 命中 {@code open_id / union_id / user_id / name} 任意一项或已学习的群内别名。
     * 旧实现只认 {@code open_id}，导致 Webhook 模式下真实 @ 偶发漏判。
     */
    static boolean webhookMentionsMatchBot(List<?> mentions, String botOpenId, String botName,
                                           Set<String> aliases) {
        if (mentions == null || mentions.isEmpty()) return false;
        boolean hasAliases = aliases != null && !aliases.isEmpty();
        for (Object item : mentions) {
            if (!(item instanceof Map<?, ?> mention)) continue;
            Object idObj = mention.get("id");
            if (idObj instanceof Map<?, ?> id) {
                if (matchesBotIdentifier(id.get("open_id"), botOpenId, aliases, hasAliases)) return true;
                if (matchesBotIdentifier(id.get("union_id"), botOpenId, aliases, hasAliases)) return true;
                if (matchesBotIdentifier(id.get("user_id"), botOpenId, aliases, hasAliases)) return true;
            }
            // 姓名兜底只在单 mention 时成立：多 mention 中的同名真人不应唤醒 bot。
            Object name = mention.get("name");
            if (mentions.size() == 1 && name instanceof String s && !s.isBlank()
                    && (s.equals(botName) || (hasAliases && aliases.contains(s)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesBotIdentifier(Object value, String botOpenId,
                                                Set<String> aliases, boolean hasAliases) {
        if (!(value instanceof String s) || s.isBlank()) return false;
        if (s.equals(botOpenId)) return true;
        return hasAliases && aliases.contains(s);
    }

    /**
     * Package-private for testing: 群聊/私聊判定。
     * <p>{@code chat_type} 缺失或未知时，只要存在 chat_id 就按群聊保守处理 ——
     * 错把群当私聊会导致“不 @ 也回复”，错把私聊当群只会漏回，后者可恢复。
     */
    static boolean resolveIsGroup(String chatType, String chatId) {
        if (chatType != null) {
            if ("group".equalsIgnoreCase(chatType) || "topic".equalsIgnoreCase(chatType)) return true;
            if ("p2p".equalsIgnoreCase(chatType) || "private".equalsIgnoreCase(chatType)) return false;
        }
        return chatId != null && !chatId.isBlank();
    }

    /** 渠道配置 {@code mention_identity_policy}；默认 closed（身份未知即丢弃群消息）。 */
    private boolean mentionIdentityFailClosed() {
        String policy = getConfigString("mention_identity_policy", MENTION_IDENTITY_POLICY_CLOSED);
        return !MENTION_IDENTITY_POLICY_OPEN.equalsIgnoreCase(policy);
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) return first;
        return second;
    }

    private void warnIdentityUnknownThrottled(String chatId, String messageId) {
        long now = System.currentTimeMillis();
        if (now - lastIdentityUnknownWarnMs < IDENTITY_UNKNOWN_WARN_INTERVAL_MS) return;
        lastIdentityUnknownWarnMs = now;
        log.warn("[feishu] require_mention=true but bot identity unknown; "
                + "mention_identity_policy=open so message {} in chat {} is allowed", messageId, chatId);
    }

    /**
     * Package-private for testing: 群消息丢弃判定。
     *
     * @param identityKnown 是否已拿到 bot 自身身份（open_id）
     * @param failClosed    身份未知时是否丢弃（默认 true）
     */
    static boolean isGroupNonMentionDrop(boolean isGroup,
                                         boolean requireMention,
                                         boolean isBotMentioned,
                                         boolean identityKnown,
                                         boolean failClosed) {
        return isGroup && requireMention && !isBotMentioned && (identityKnown || failClosed);
    }

    /** 兼容旧签名：默认 fail-closed（与线上默认策略一致）。 */
    static boolean isGroupNonMentionDrop(boolean isGroup,
                                         boolean requireMention,
                                         boolean isBotMentioned,
                                         String botOpenId) {
        return isGroupNonMentionDrop(isGroup, requireMention, isBotMentioned, botOpenId != null, true);
    }

    /**
     * 第二道闸：把入站时算好的三态透传给共享的 {@code shouldProcess}。
     * 适配器级闸门仍是最权威的一道，这里只兜底未来新增的入口。
     */
    @Override
    protected Boolean detectBotMention(ChannelMessage message) {
        return message != null ? message.getBotMentioned() : null;
    }

    /**
     * 路由层二级闸：飞书群聊默认要求 @ 机器人。
     * <p>与适配器内 {@code isGroupNonMentionDrop} 同源，保证任何绕过
     * {@code onMessage} 的新入口仍被拦截。
     */
    @Override
    public boolean requiresBotMention(ChannelEntity channelEntity) {
        return getConfigBoolean("require_mention", true);
    }

    /**
     * 健康位：显式关闭 → off；开启但拿不到 bot 身份 → degraded；否则 ok。
     * 供 {@code /api/v1/channels/{id}/mention-gate} 展示，便于快速判断
     * “群里怎么不回了 / 怎么不 @ 也回”。
     */
    @Override
    public String mentionGateStatus() {
        if (!getConfigBoolean("require_mention", true)) {
            return "off";
        }
        return botOpenId != null ? "ok" : "degraded";
    }

    /**
     * Fetches the bot's own open_id once and caches it. Returns {@code null}
     * when the identity is unavailable; callers (currently the
     * {@code require_mention} gate) treat {@code null} as "identity unknown"
     * and fall open so a transient API outage doesn't silence the bot.
     *
     * <p>Concurrent callers share a single API roundtrip via
     * {@link #botOpenIdLock}. On failure, {@link #botOpenIdLastFailureMs} is
     * stamped so callers within the next {@link #BOT_OPENID_FAILURE_BACKOFF_MS}
     * ms return {@code null} immediately instead of triggering a fresh 5 s
     * synchronous fetch per inbound message.
     */
    private String getBotOpenId() {
        String cached = botOpenId;
        if (cached != null) return cached;
        if (withinFailureBackoff()) return null;
        synchronized (botOpenIdLock) {
            // Re-check under the lock — another thread may have populated the
            // cache or stamped a fresh failure while we were waiting.
            if (botOpenId != null) return botOpenId;
            if (withinFailureBackoff()) return null;
            try {
                ensureTokenValid();
                String apiBase = getApiBaseUrl();
                HttpResponse<String> response = sendApi("bot_info", token -> HttpRequest.newBuilder()
                        .uri(URI.create(apiBase + "/open-apis/bot/v3/info"))
                        .header("Authorization", "Bearer " + token)
                        .GET());
                Map<?, ?> body = objectMapper.readValue(response.body(), Map.class);
                Map<?, ?> bot = (Map<?, ?>) body.get("bot");
                if (bot != null && bot.get("open_id") instanceof String openId && !openId.isBlank()) {
                    botOpenId = openId;
                    if (bot.get("app_name") instanceof String name && !name.isBlank()) {
                        botName = name;
                    }
                    log.info("[feishu] Bot info fetched: open_id={}, name={}", openId, botName);
                    return openId;
                }
                // 2xx with no bot.open_id field → treat as transient failure.
                botOpenIdLastFailureMs = System.currentTimeMillis();
                log.warn("[feishu] /open-apis/bot/v3/info returned no bot.open_id; require_mention gate falls open for {}s",
                        BOT_OPENID_FAILURE_BACKOFF_MS / 1000);
            } catch (Exception e) {
                botOpenIdLastFailureMs = System.currentTimeMillis();
                log.warn("[feishu] Failed to fetch bot open_id (require_mention gate falls open for {}s): {}",
                        BOT_OPENID_FAILURE_BACKOFF_MS / 1000, e.getMessage());
            }
            return null;
        }
    }

    private boolean withinFailureBackoff() {
        long last = botOpenIdLastFailureMs;
        return last != 0L && System.currentTimeMillis() - last < BOT_OPENID_FAILURE_BACKOFF_MS;
    }

    // ==================== Token 管理 ====================

    /**
     * 定时刷新 Token：每隔 (expireSeconds - 300) 秒刷新一次
     */
    private void scheduleTokenRefresh() {
        // Token 默认有效期 7200s，提前 5 分钟刷新 => 周期 6900s
        long refreshIntervalSeconds = Math.max(300, 7200 - 300);
        tokenRefreshFuture = ensureReconnectScheduler().scheduleAtFixedRate(() -> {
            if (!running.get()) return;
            try {
                refreshTenantAccessToken();
                log.debug("[feishu] Scheduled token refresh succeeded");
            } catch (Exception e) {
                log.warn("[feishu] Scheduled token refresh failed: {}, will retry on next interval",
                        e.getMessage());
                lastError = "Token refresh failed: " + e.getMessage();
            }
        }, refreshIntervalSeconds, refreshIntervalSeconds, TimeUnit.SECONDS);
        log.info("[feishu] Token auto-refresh scheduled every {}s", refreshIntervalSeconds);
    }

    /**
     * 获取/刷新 tenant_access_token。
     * <p>单飞：抢到 {@link #tokenLock} 的调用者真正发起请求，其余调用者排队后
     * 直接复用它刷新的结果（双检）。失败时记录时间戳并抛给调用方。
     */
    private void refreshTenantAccessToken() {
        tokenLock.lock();
        try {
            doRefreshTenantAccessToken();
            tokenLastFailureMs = 0L;
        } finally {
            tokenLock.unlock();
        }
    }

    /** 真正发起 token 请求；调用方必须持有 {@link #tokenLock}。 */
    private void doRefreshTenantAccessToken() {
        String appId = getConfigString("app_id");
        String appSecret = getConfigString("app_secret");
        String apiBase = getApiBaseUrl();

        try {
            String jsonBody = objectMapper.writeValueAsString(Map.of(
                    "app_id", appId,
                    "app_secret", appSecret
            ));

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiBase + "/open-apis/auth/v3/tenant_access_token/internal"))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            @SuppressWarnings("unchecked")
            Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);

            Integer code = result.get("code") instanceof Number n ? n.intValue() : null;
            if (code != null && code != 0) {
                throw new RuntimeException("Feishu API error: code=" + code + ", msg=" + result.get("msg"));
            }

            this.tenantAccessToken = (String) result.get("tenant_access_token");
            Object expire = result.get("expire");
            int expireSeconds = expire instanceof Number n ? n.intValue() : 7200;
            // 提前 5 分钟进入刷新窗口，避免"刚校验通过就过期"的竞态。
            this.tokenExpireTime = System.currentTimeMillis() + (expireSeconds - 300) * 1000L;

            log.info("[feishu] tenant_access_token refreshed, expires in {}s", expireSeconds);

        } catch (Exception e) {
            log.error("[feishu] Failed to refresh tenant_access_token: {}", e.getMessage(), e);
            throw new RuntimeException("Token refresh failed: " + e.getMessage(), e);
        }
    }

    /**
     * 确保 token 可用；单飞 + 失败退避。
     * <p>刷新失败时保留旧 token（若有），并在 {@link #TOKEN_FAILURE_BACKOFF_MS}
     * 内不再重试，避免并发 401 引发 token 端点雪崩。
     */
    void ensureTokenValid() {
        if (isTokenFresh()) return;
        tokenLock.lock();
        try {
            if (isTokenFresh()) return;
            if (withinTokenFailureBackoff()) return;
            try {
                doRefreshTenantAccessToken();
                tokenLastFailureMs = 0L;
            } catch (Exception e) {
                tokenLastFailureMs = System.currentTimeMillis();
                log.warn("[feishu] On-demand token refresh failed (backoff {}s): {}",
                        TOKEN_FAILURE_BACKOFF_MS / 1000, e.getMessage());
            }
        } finally {
            tokenLock.unlock();
        }
    }

    private boolean isTokenFresh() {
        return tenantAccessToken != null && System.currentTimeMillis() < tokenExpireTime;
    }

    private boolean withinTokenFailureBackoff() {
        long last = tokenLastFailureMs;
        return last != 0L && System.currentTimeMillis() - last < TOKEN_FAILURE_BACKOFF_MS;
    }

    // ==================== Domain 国际化 ====================

    /**
     * 获取 API 基础 URL
     * domain=feishu → https://open.feishu.cn
     * domain=lark  → https://open.larksuite.com
     */
    private String getApiBaseUrl() {
        String domain = getConfigString("domain", "feishu");
        return com.aiworker.channel.config.ChannelApiUrls.feishu(domain);
    }

    // ==================== 统一 HTTP 调用 ====================

    /** 连接超时（DNS + TCP + TLS 握手）。 */
    private static final Duration FEISHU_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    /** 普通 API 请求超时。 */
    private static final Duration FEISHU_API_TIMEOUT = Duration.ofSeconds(10);
    /** 媒体上传/下载超时（文件体大，放宽到 30s）。 */
    private static final Duration FEISHU_TRANSFER_TIMEOUT = Duration.ofSeconds(30);
    /** 频控重试上限（不含首次尝试）。 */
    static final int FEISHU_HTTP_MAX_RETRIES = 2;
    private static final long FEISHU_RETRY_BASE_MS = 500L;

    /**
     * 统一的 JSON API 调用：固定超时 + 频控退避 + 401 刷新重试 + 指标。
     *
     * <p>{@code requestFactory} 每次尝试都重新构建请求并注入当前 Bearer
     * token —— 401 触发强制刷新后，重试必须带上新 token，不能复用旧请求。
     * 429 / 飞书频控码按指数退避重试至多 {@link #FEISHU_HTTP_MAX_RETRIES} 次；
     * 401 / token 失效只强刷一次；其余错误原样返回，由调用方按业务码处理。
     */
    private HttpResponse<String> sendApi(
            String tag,
            java.util.function.Function<String, HttpRequest.Builder> requestFactory)
            throws IOException, InterruptedException {
        HttpClient client = httpClient;
        if (client == null) {
            throw new IOException("feishu channel not started");
        }
        int rateLimitRetries = 0;
        boolean unauthorizedRetried = false;
        long backoffMs = FEISHU_RETRY_BASE_MS;
        while (true) {
            ensureTokenValid();
            String token = tenantAccessToken != null ? tenantAccessToken : "";
            HttpRequest request = requestFactory.apply(token)
                    .timeout(FEISHU_API_TIMEOUT)
                    .build();
            long startedAt = System.nanoTime();
            HttpResponse<String> response;
            try {
                response = client.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (java.net.http.HttpTimeoutException e) {
                io.micrometer.core.instrument.Metrics.globalRegistry
                        .counter("feishu.http.timeouts", "api", tag).increment();
                throw e;
            }
            io.micrometer.core.instrument.Metrics.globalRegistry
                    .timer("feishu.http.duration", "api", tag)
                    .record(System.nanoTime() - startedAt, java.util.concurrent.TimeUnit.NANOSECONDS);

            if (isUnauthorizedResponse(response) && !unauthorizedRetried) {
                unauthorizedRetried = true;
                io.micrometer.core.instrument.Metrics.globalRegistry
                        .counter("feishu.http.retries", "api", tag, "reason", "unauthorized").increment();
                forceRefreshTokenQuietly();
                continue;
            }
            if (isRateLimitedResponse(response) && rateLimitRetries < FEISHU_HTTP_MAX_RETRIES) {
                rateLimitRetries++;
                io.micrometer.core.instrument.Metrics.globalRegistry
                        .counter("feishu.http.retries", "api", tag, "reason", "rate_limited").increment();
                Thread.sleep(backoffMs + java.util.concurrent.ThreadLocalRandom.current().nextLong(100));
                backoffMs *= 2;
                continue;
            }
            if (response.statusCode() >= 400 || isRateLimitedResponse(response)) {
                io.micrometer.core.instrument.Metrics.globalRegistry
                        .counter("feishu.http.errors", "api", tag,
                                "status", String.valueOf(response.statusCode()))
                        .increment();
            }
            return response;
        }
    }

    private boolean isRateLimitedResponse(HttpResponse<String> response) {
        return response.statusCode() == 429
                || hasFeishuCode(response, 99991400, 99991401);
    }

    private boolean isUnauthorizedResponse(HttpResponse<String> response) {
        return response.statusCode() == 401
                || hasFeishuCode(response, 99991661, 99991663, 99991668);
    }

    /** 飞书频控/鉴权错误常以 HTTP 200 + 业务 code 返回，需解析 body 才能识别。 */
    private boolean hasFeishuCode(HttpResponse<String> response, int... codes) {
        String body = response.body();
        if (body == null || body.isEmpty()) return false;
        try {
            com.fasterxml.jackson.databind.JsonNode code = objectMapper.readTree(body).get("code");
            if (code == null || !code.isInt()) return false;
            for (int expected : codes) {
                if (code.asInt() == expected) return true;
            }
        } catch (Exception ignore) {
            // 非 JSON 响应（网关错误页等）无法按业务码判断
        }
        return false;
    }

    /** 401 后强制刷新一次；失败保留旧 token 并进入退避窗口。 */
    private void forceRefreshTokenQuietly() {
        tokenLock.lock();
        try {
            doRefreshTenantAccessToken();
            tokenLastFailureMs = 0L;
        } catch (Exception e) {
            tokenLastFailureMs = System.currentTimeMillis();
            log.warn("[feishu] Forced token refresh failed: {}", e.getMessage());
        } finally {
            tokenLock.unlock();
        }
    }

    // ==================== Webhook 处理 ====================

    /** 飞书签名的重放窗口：时间戳与本机时钟偏差不得超过 5 分钟。 */
    private static final long WEBHOOK_MAX_SKEW_SECONDS = 300L;

    /**
     * 生产入口：校验飞书签名、按需 AES 解密，再交给事件处理。
     *
     * <p>安全语义（fail-closed）：
     * <ul>
     *   <li>{@code encrypt_key} 已配置（webhook 模式启动时强制要求）时，
     *       缺少 {@code X-Lark-Request-Timestamp/Nonce/Signature} 或不匹配一律 401；</li>
     *   <li>时间戳超出 ±5 分钟视为重放；</li>
     *   <li>请求体含 {@code encrypt} 时用 {@code SHA256(encrypt_key)} 为密钥做
     *       AES-256-CBC 解密（密文前 16 字节为 IV）；</li>
     *   <li>配置了 {@code verification_token} 时还要比对事件里的 token。</li>
     * </ul>
     *
     * @throws FeishuWebhookAuthException 任一校验失败，调用方应返回 401 且不路由
     */
    public Map<String, Object> handleWebhookRaw(String rawBody,
                                                String timestamp,
                                                String nonce,
                                                String signature) {
        String encryptKey = getConfigString("encrypt_key", null);
        boolean encryptedAtRest = encryptKey != null && !encryptKey.isBlank();
        if (encryptedAtRest) {
            verifyWebhookSignature(rawBody, timestamp, nonce, signature, encryptKey);
        }

        Map<String, Object> payload;
        try {
            if (rawBody == null || rawBody.isBlank()) {
                throw new IllegalArgumentException("empty body");
            }
            payload = objectMapper.readValue(rawBody, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            log.warn("[feishu] Invalid webhook body: {}", e.getMessage());
            return Map.of("code", 0);
        }

        if (encryptedAtRest) {
            Object encrypted = payload.get("encrypt");
            if (encrypted instanceof String s && !s.isBlank()) {
                payload = decryptWebhookPayload(s, encryptKey);
            }
            verifyVerificationToken(payload);
        }
        return processWebhookPayload(payload);
    }

    /** 校验 {@code sha256(timestamp + nonce + encrypt_key + body)} 与重放窗口。 */
    private void verifyWebhookSignature(String body, String timestamp, String nonce,
                                        String signature, String encryptKey) {
        if (timestamp == null || timestamp.isBlank()
                || nonce == null || nonce.isBlank()
                || signature == null || signature.isBlank()) {
            throw new FeishuWebhookAuthException("missing signature headers");
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            throw new FeishuWebhookAuthException("invalid timestamp");
        }
        long nowSeconds = System.currentTimeMillis() / 1000L;
        if (Math.abs(nowSeconds - ts) > WEBHOOK_MAX_SKEW_SECONDS) {
            throw new FeishuWebhookAuthException("timestamp outside replay window");
        }
        String expected = sha256Hex(timestamp + nonce + encryptKey + (body == null ? "" : body));
        if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8))) {
            throw new FeishuWebhookAuthException("signature mismatch");
        }
    }

    /** AES-256-CBC / PKCS7：key=SHA256(encrypt_key)，IV=密文前 16 字节。 */
    private Map<String, Object> decryptWebhookPayload(String encrypted, String encryptKey) {
        try {
            byte[] key = MessageDigest.getInstance("SHA-256")
                    .digest(encryptKey.getBytes(StandardCharsets.UTF_8));
            byte[] data = Base64.getDecoder().decode(encrypted);
            if (data.length <= 32) {
                throw new IllegalArgumentException("ciphertext too short");
            }
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(Arrays.copyOfRange(data, 0, 16)));
            byte[] plain = cipher.doFinal(data, 16, data.length - 16);
            return objectMapper.readValue(new String(plain, StandardCharsets.UTF_8),
                    new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            log.warn("[feishu] Webhook decrypt failed: {}", e.getMessage());
            throw new FeishuWebhookAuthException("decryption failed");
        }
    }

    /** v2 事件 token 在 {@code header.token}，v1（url_verification）在顶层 {@code token}。 */
    private void verifyVerificationToken(Map<String, Object> payload) {
        String expected = getConfigString("verification_token", null);
        if (expected == null || expected.isBlank()) {
            return;
        }
        String actual = null;
        Object header = payload.get("header");
        if (header instanceof Map<?, ?> h && h.get("token") != null) {
            actual = h.get("token").toString();
        } else if (payload.get("token") != null) {
            actual = payload.get("token").toString();
        }
        if (actual == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8))) {
            throw new FeishuWebhookAuthException("verification token mismatch");
        }
    }

    private static String sha256Hex(String input) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * 处理飞书 Event Subscription 回调
     * 由 ChannelWebhookController 调用
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> handleWebhook(Map<String, Object> payload) {
        return processWebhookPayload(payload);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> processWebhookPayload(Map<String, Object> payload) {
        // 处理 URL 验证请求
        String type = (String) payload.get("type");
        if ("url_verification".equals(type)) {
            String challenge = (String) payload.get("challenge");
            log.info("[feishu] URL verification challenge received");
            return Map.of("challenge", challenge != null ? challenge : "");
        }

        try {
            // 解析 v2 事件格式
            Map<String, Object> header = (Map<String, Object>) payload.get("header");
            Map<String, Object> event = (Map<String, Object>) payload.get("event");

            if (header == null || event == null) {
                log.warn("[feishu] Invalid event payload: missing header or event");
                return Map.of("code", 0);
            }

            String eventType = (String) header.get("event_type");
            if (!"im.message.receive_v1".equals(eventType)) {
                log.debug("[feishu] Ignoring event type: {}", eventType);
                return Map.of("code", 0);
            }

            // 解析消息
            Map<String, Object> message = (Map<String, Object>) event.get("message");
            if (message == null) {
                return Map.of("code", 0);
            }

            String messageId = (String) message.get("message_id");
            String messageType = (String) message.get("message_type");
            String contentStr = (String) message.get("content");
            String chatId = (String) message.get("chat_id");
            // 部分事件版本把 chat_type 放在 event 级而不是 message 级；
            // 两处都读不到时由 resolveIsGroup 按“保守按群聊”处理。
            String chatType = firstNonBlank((String) message.get("chat_type"), (String) event.get("chat_type"));
            String parentId = (String) message.get("parent_id");
            String threadId = firstNonBlank((String) message.get("thread_id"), (String) event.get("thread_id"));

            // 提取发送者 open_id
            Map<String, Object> sender = (Map<String, Object>) event.get("sender");
            String senderOpenId = null;
            if (sender != null) {
                Map<String, Object> senderIdObj = (Map<String, Object>) sender.get("sender_id");
                if (senderIdObj != null) {
                    senderOpenId = (String) senderIdObj.get("open_id");
                }
            }

            // 自身消息回环过滤（与 WebSocket 分支一致）。
            if (senderOpenId != null && senderOpenId.equals(getBotOpenId())) {
                log.info("[feishu] Dropping self-originated webhook message: messageId={}", messageId);
                return Map.of("code", 0);
            }

            boolean isBotMentioned = isBotMentionedInWebhookMessage(message, chatId);
            handleFeishuMessage(messageId, messageType, contentStr, chatId, chatType, senderOpenId, parentId, threadId,
                    isBotMentioned, FeishuMentionNames.fromWebhook(message.get("mentions")), payload);

        } catch (Exception e) {
            log.error("[feishu] Failed to handle webhook: {}", e.getMessage(), e);
        }

        return Map.of("code", 0);
    }

    // ==================== 统一消息处理入口 ====================

    /**
     * 统一消息处理入口（Webhook 和 WebSocket 共用）
     *
     * @param messageId    消息 ID
     * @param messageType  消息类型（text/image/post/file/audio/media）
     * @param contentStr   消息内容 JSON 字符串
     * @param chatId       群组 ID（私聊为 null）
     * @param chatType     "p2p" 或 "group"
     * @param senderOpenId 发送者 open_id
     * @param parentId     被引用消息的 message_id（无引用时为 null）
     * @param mentionNames 本次事件 mentions 里的真名映射（占位符 / 用户 ID → 真实姓名）
     * @param rawPayload   原始负载（用于调试）
     */
    private void handleFeishuMessage(String messageId, String messageType, String contentStr,
                                      String chatId, String chatType, String senderOpenId,
                                      String parentId, String threadId, boolean isBotMentioned,
                                      FeishuMentionNames mentionNames, Object rawPayload) {
        // Per-chat recent file cache: always download file messages (even
        // without @mention) so they can be auto-associated with follow-up
        // text messages in the same chat.
        // chat_type 缺失时按“群聊”保守处理：宁可漏回，也不能把群消息当私聊回。
        boolean isGroup = resolveIsGroup(chatType, chatId);
        boolean isFileMessage = "file".equals(messageType) || "image".equals(messageType)
                || "audio".equals(messageType) || "media".equals(messageType);
        // Compute conversationId once — used as cache key for both write (cacheRecentFile)
        // and read (injectRecentFiles), and as the directory name under data/chat-uploads/.
        // It MUST equal the id ChannelMessageRouter derives for this chat: the routed
        // ChannelMessage carries chatId = (isGroup ? shortSuffix : null), so the router
        // resolves it to feishu:{shortSuffix} for groups and feishu:{senderId} for DMs.
        // ChatUploadResolver locates attachments under data/chat-uploads/{that id}/, and the
        // prompt only exposes the file name (not its path) to the model — so if this id does
        // not match, ReadFileTool / DocumentExtractTool cannot find the cached file.
        String shortSuffix = generateShortSessionSuffix(chatId, senderOpenId, isGroup);
        // 群会话改用完整 chatId，但存量旧会话仍在 legacy 后缀下：读时别名回退，
        // 让升级前已存在的群沿用旧 conversationId 延续，不重写存量行。
        if (isGroup && chatId != null) {
            shortSuffix = resolveGroupSessionSuffix(chatId);
            // 话题群：每个话题独立会话，避免同一群的不同话题互相阻塞。
            // 用 ~t + 短哈希，既短又不与 ~N 代际后缀冲突（代际只认纯数字）。
            if (threadId != null && !threadId.isBlank()) {
                shortSuffix = shortSuffix + "~t" + sha256Hex(threadId).substring(0, 12);
            }
        }
        String conversationId = buildConversationId(shortSuffix, senderOpenId, isGroup,
                channelEntity != null ? channelEntity.getId() : null);
        // 会话轮转（/new 或空闲自动新会话）会追加 ~N 代际后缀；附件目录必须与
        // 路由最终落库的 conversationId 一致，否则 ReadFileTool 找不到文件。
        // 测试里 router 是 mock（返回 null）时退回基础 id。
        if (messageRouter != null && conversationId != null) {
            String previewed = messageRouter.previewInboundConversationId(conversationId);
            if (previewed != null) conversationId = previewed;
        }

        String stagedUploadPath = null;
        if (isFileMessage) {
            stagedUploadPath = cacheRecentFile(messageId, messageType, contentStr, conversationId);
        }

        // require_mention 群聊过滤：默认群聊必须 @机器人才响应，私聊不受影响。
        // 身份未知时按 mention_identity_policy 决定（默认 closed：丢弃，避免
        // “拉不到 bot 身份反而放行，导致不 @ 也回复”）。
        boolean requireMention = getConfigBoolean("require_mention", true);
        boolean identityKnown = botOpenId != null;
        boolean failClosed = mentionIdentityFailClosed();
        boolean dropped = isGroupNonMentionDrop(isGroup, requireMention, isBotMentioned,
                identityKnown, failClosed);
        if (isGroup) {
            String reason = !requireMention ? "require_mention_off"
                    : isBotMentioned ? "mentioned"
                    : identityKnown ? "not_mentioned" : "identity_unknown";
            MentionTrack track = messageId != null ? mentionTracker.get(messageId) : null;
            String matchSource = !isBotMentioned ? "none"
                    : track == null ? "webhook"
                    : track.source == MentionMatch.NAME ? "name" : "id";
            // 一条消息一行，运维可据此回答「为什么回 / 为什么没回」。
            log.info("[feishu] mention gate {}: chatId={}, messageId={}, chatType={}, "
                            + "requireMention={}, identityKnown={}, mentioned={}, matchSource={}, policy={}, reason={}",
                    dropped ? "DROP" : "ALLOW", chatId, messageId, chatType, requireMention, identityKnown,
                    isBotMentioned, matchSource,
                    failClosed ? MENTION_IDENTITY_POLICY_CLOSED : MENTION_IDENTITY_POLICY_OPEN, reason);
            if (dropped || (requireMention && !isBotMentioned && !identityKnown)) {
                if (!dropped) warnIdentityUnknownThrottled(chatId, messageId);
            }
        }
        if (dropped) {
            return;
        }

        // Early duplicate gate. The authoritative claim happens once, in
        // ChannelMessageRouter.enqueue; this peek only spares a redelivery the
        // side effects below (the "received" reaction, media downloads) that
        // would otherwise fire again before the router ever sees the message.
        if (messageRouter.isDuplicateInbound(channelEntity.getId(), messageId)) {
            log.debug("[feishu] Duplicate message_id: {}, skipping", messageId);
            return;
        }

        // 添加消息反应（非阻塞，表示"已收到"）
        if (messageId != null && getConfigBoolean("enable_reaction", true)) {
            addReactionAsync(messageId, "THUMBSUP");
        }

        // 发送者名字：mentions 里有就用（零 API），否则走简化版 Contact API（已开通
        // contact:user.base:readonly），都不行才降级为 open_id 后缀。
        String senderName = mentionNames != null ? mentionNames.nameForId(senderOpenId) : null;
        if (senderName == null && senderOpenId != null
                && getConfigBoolean("enable_nickname_cache", true)) {
            // 先试通讯录 API；不在应用通讯录可见范围时，回退到群成员 API
            // （群成员接口不要求 contact:user.base:readonly，实测可查到全部群成员姓名）
            senderName = getUserName(senderOpenId);
            if (senderName == null && chatId != null && !chatId.isBlank()) {
                senderName = getGroupNameByOpenId(chatId, senderOpenId);
            }
        }
        if (senderName == null) {
            senderName = senderOpenId != null && senderOpenId.length() > 6
                    ? senderOpenId.substring(senderOpenId.length() - 6)
                    : senderOpenId;
        }

        // 解析消息内容：正文里的 @_user_N 用 mentions 真名替换
        List<MessageContentPart> contentParts = new ArrayList<>();
        String textContent = extractContentParts(messageId, messageType, contentStr, contentParts,
                stagedUploadPath, mentionNames);

        if (contentParts.isEmpty() && (textContent == null || textContent.isBlank())) {
            log.debug("[feishu] Empty message content, ignoring");
            return;
        }

        // 引用消息（用户在飞书里"引用"了之前的某条消息回复）：拉取被引用消息内容并注入上下文，
        // 让 agent 能理解 "解释一下" 这种缺主语的引用回复 —— 不然就只看到"解释一下"三个字。
        if (parentId != null && !parentId.isBlank() && getConfigBoolean("enable_quoted_context", true)) {
            String quotedText = fetchQuotedMessageText(parentId);
            if (quotedText != null && !quotedText.isBlank()) {
                String prefix = "[引用消息: " + quotedText + "]\n";
                textContent = prefix + (textContent != null ? textContent : "");
                // 同步加一个 text part 到最前面，让多模态消息也能看到引用上下文
                contentParts.add(0, MessageContentPart.text(prefix));
            }
        }

        // Auto-associate recent files: inject file/image parts from the
        // per-chat cache so the agent can see files sent earlier in the
        // same conversation (user sends file → asks about it in text).
        if (!isFileMessage && conversationId != null) {
            textContent = injectRecentFiles(conversationId, contentParts, textContent);
        }

        // shortSuffix already computed above (kept consistent with conversationId).
        ChannelMessage channelMessage = ChannelMessage.builder()
                .messageId(messageId)
                .channelType(CHANNEL_TYPE)
                .senderId(senderOpenId)
                .senderName(senderName)
                .chatId(isGroup ? shortSuffix : null)
                .content(textContent != null ? textContent : "")
                .contentType(messageType)
                .contentParts(contentParts)
                .inputMode("audio".equals(messageType) ? "voice" : "text")
                .timestamp(LocalDateTime.now())
                .rawPayload(rawPayload)
                .botMentioned(isBotMentioned)
                .replyToMessageId(parentId)
                .threadId(threadId)
                .build();

        // replyToken ��留完整 chatId（��送消息需要完整 ID）
        channelMessage.setReplyToken(chatId);
        onMessage(channelMessage);
    }

    // ==================== 消息反应 ====================

    /**
     * Acknowledge a successful agent reply by reacting to the inbound
     * message with a "DONE" (✅) emoji. Gated by {@code enable_done_reaction}
     * (default true) — operators that prefer a quiet UI can disable it
     * without losing the existing inbound "THUMBSUP" ack.
     */
    @Override
    public void onAgentCompleted(ChannelMessage inboundMessage) {
        if (inboundMessage == null) return;
        String messageId = inboundMessage.getMessageId();
        if (messageId == null || messageId.isBlank()) return;
        if (!getConfigBoolean("enable_done_reaction", true)) return;
        addReactionAsync(messageId, "DONE");
    }

    // ==================== Approval card ====================

    /**
     * Card-button approval is the canonical path for Feishu when the
     * dispatcher is wired. Tells {@code ChannelMessageRouter} not to
     * auto-cancel pending approvals on subsequent user messages —
     * users decide via clicking, not by typing {@code /approve}.
     * Returns false only in legacy / test contexts where the
     * dispatcher isn't injected (the inherited text-flow path applies).
     */
    @Override
    public boolean usesInteractiveApprovalCards() {
        return cardDispatcher != null;
    }

    /**
     * Render the approval notice as a Schema-2.0 interactive button card
     * so the user can approve / deny in-channel without bouncing to the
     * web UI. Falls back to the inherited markdown-text path when the
     * dispatcher isn't wired (legacy constructors / test rigs), the
     * card oversizes, or the platform refuses to deliver.
     */
    @Override
    public void sendApprovalNotice(String targetId,
            com.aiworker.channel.notification.ApprovalNotice notice) {
        if (cardDispatcher == null || notice == null || targetId == null) {
            super.sendApprovalNotice(targetId, notice);
            return;
        }
        var kindOpt = cardDispatcher.lookupByName(
                com.aiworker.channel.feishu.cards.tool_guard.ToolGuardCardKindFactory.KIND_NAME);
        if (kindOpt.isEmpty()) {
            super.sendApprovalNotice(targetId, notice);
            return;
        }
        try {
            Map<String, Object> cardJson = kindOpt.get().renderer().render(notice);
            boolean sent = sendCard(targetId, cardJson);
            if (!sent) {
                log.warn("[feishu-toolguard] sendCard returned false; falling back to text");
                super.sendApprovalNotice(targetId, notice);
            }
        } catch (com.aiworker.channel.cards.CardOversizedException e) {
            log.warn("[feishu-toolguard] approval card oversized ({}); falling back to text", e.getMessage());
            super.sendApprovalNotice(targetId, notice);
        } catch (Exception e) {
            log.error("[feishu-toolguard] render/send approval card failed; falling back to text: {}",
                    e.getMessage(), e);
            super.sendApprovalNotice(targetId, notice);
        }
    }

    /**
     * Dispatch a {@code P2CardActionTrigger} (button click on an
     * interactive card) to the matching {@code FeishuCardKind} via the
     * dispatcher and propagate the kind's response back to Feishu so
     * the card can update in-place. Returns null when no dispatcher is
     * wired or no kind matches the action prefix — Feishu leaves the
     * original card unchanged in that case.
     */
    private com.lark.oapi.event.cardcallback.model.P2CardActionTriggerResponse handleCardActionTrigger(
            com.lark.oapi.event.cardcallback.model.P2CardActionTrigger event) {
        if (cardDispatcher == null || event == null || event.getEvent() == null) {
            return null;
        }
        com.lark.oapi.event.cardcallback.model.P2CardActionTriggerData data = event.getEvent();
        com.lark.oapi.event.cardcallback.model.CallBackAction action = data.getAction();
        if (action == null || action.getValue() == null) {
            return null;
        }
        Object actionField = action.getValue().get("action");
        String actionStr = actionField != null ? actionField.toString() : null;
        var kindOpt = cardDispatcher.lookupByAction(actionStr);
        if (kindOpt.isEmpty()) {
            log.debug("[feishu] No card kind registered for action={}", actionStr);
            return null;
        }
        return kindOpt.get().handler().handle(this, data);
    }

    /**
     * Re-enter the router as if the given message arrived from this
     * channel. Used by the tool-guard card handler to re-emit the
     * button click as a synthetic {@code /approve <pendingId>} or
     * {@code /deny <pendingId>} so the router runs its canonical
     * text-approve path ({@code resolveAndConsume + replay}).
     *
     * <p>External callers must go through {@link #onMessage}; this is
     * the in-package fast lane that skips the WS / webhook decode.
     */
    public void injectSyntheticMessage(ChannelMessage message) {
        messageRouter.enqueue(message, this, channelEntity);
    }

    /**
     * 非阻塞地给消息添加表情反应。交给共享的有界反应池（队列满即丢弃），
     * 不再为每条消息新建线程。失败只 log.debug 不影响主流程。
     */
    private void addReactionAsync(String messageId, String emojiType) {
        Runnable work = () -> {
            try {
                ensureTokenValid();
                String apiBase = getApiBaseUrl();
                String jsonBody = objectMapper.writeValueAsString(Map.of(
                        "reaction_type", Map.of("emoji_type", emojiType)
                ));

                HttpResponse<String> response = sendApi("reaction", token -> HttpRequest.newBuilder()
                        .uri(URI.create(apiBase + "/open-apis/im/v1/messages/" + messageId + "/reactions"))
                        .header("Content-Type", "application/json; charset=utf-8")
                        .header("Authorization", "Bearer " + token)
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody)));
                if (response.statusCode() != 200) {
                    log.debug("[feishu] Add reaction failed: status={}, body={}", response.statusCode(), response.body());
                } else {
                    log.debug("[feishu] Reaction {} added to message {}", emojiType, messageId);
                }
            } catch (Exception e) {
                log.debug("[feishu] Add reaction error: {}", e.getMessage());
            }
        };
        java.util.concurrent.ThreadPoolExecutor pool = this.reactionExecutor;
        if (pool != null && !pool.isShutdown()) {
            pool.execute(work);
        }
    }

    // ==================== 发送者姓名（轻量 Contact API 兜底） ====================

    /**
     * 用 open_id 查发送者真名。仅在事件 mentions 里没有该人时才调用。
     * <p>不缓存、不降级：权限缺失或接口抖动时返回 null，由调用方降级为 open_id 后缀。
     * 需要应用开通 {@code contact:user.base:readonly}。
     */
    @SuppressWarnings("unchecked")
    private String getUserName(String openId) {
        if (openId == null || openId.isBlank()) return null;
        try {
            ensureTokenValid();
            HttpResponse<String> response = sendApi("contact_user", token -> HttpRequest.newBuilder()
                    .uri(URI.create(getApiBaseUrl() + "/open-apis/contact/v3/users/"
                            + openId + "?user_id_type=open_id"))
                    .header("Authorization", "Bearer " + token)
                    .GET());
            if (response.statusCode() == 200) {
                Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
                if (result.get("code") instanceof Number n && n.intValue() == 0) {
                    Map<String, Object> data = (Map<String, Object>) result.get("data");
                    if (data != null && data.get("user") instanceof Map<?, ?> userObj) {
                        Map<String, Object> user = (Map<String, Object>) userObj;
                        String name = user.get("name") instanceof String s ? s.trim() : null;
                        if (name == null || name.isBlank()) {
                            name = user.get("en_name") instanceof String s ? s.trim() : null;
                        }
                        if (name != null && !name.isBlank()) {
                            log.info("[feishu] getUserName OK: {} -> {}", openId, name);
                            return name;
                        }
                    }
                } else {
                    // 41050 = no user authority (not in app's contact scope);
                    // 99991672 etc = user not found. Distinguish for diagnosis.
                    log.info("[feishu] getUserName API error for {}: code={}, msg={}",
                            openId, result.get("code"), result.get("msg"));
                }
            } else {
                log.info("[feishu] getUserName HTTP {} for {}", response.statusCode(), openId);
            }
        } catch (Exception e) {
            log.warn("[feishu] getUserName failed for {}: {}", openId, e.getMessage());
        }
        return null;
    }

    /**
     * 从群成员列表按 open_id 查姓名。
     *
     * <p>通讯录 API（contact/v3/users）受应用通讯录可见范围限制，群里的部分成员
     * （如外部协作者、后加入的成员）会返回 41050 no user authority。但群成员接口
     * （im/v1/chats/{chat_id}/members）只要求机器人在这个群里，能返回全部成员姓名。
     * 这里作为通讯录 API 失败后的兜底，避免显示成 open_id 后 6 位。
     *
     * <p>需要 {@code im:chat:readonly} 权限（飞书长连接机器人已具备）。
     */
    @SuppressWarnings("unchecked")
    private String getGroupNameByOpenId(String chatId, String openId) {
        if (chatId == null || chatId.isBlank() || openId == null || openId.isBlank()) return null;
        try {
            ensureTokenValid();
            String url = getApiBaseUrl() + "/open-apis/im/v1/chats/"
                    + java.net.URLEncoder.encode(chatId, java.nio.charset.StandardCharsets.UTF_8)
                    + "/members?page_size=100";

            // 群成员可能超过 100，翻页查找（最多 10 页，避免异常流量）
            String pageToken = null;
            for (int page = 0; page < 10; page++) {
                String pageUrl = pageToken == null ? url : url + "&page_token="
                        + java.net.URLEncoder.encode(pageToken, java.nio.charset.StandardCharsets.UTF_8);
                HttpResponse<String> response = sendApi("group_members", token -> HttpRequest.newBuilder()
                        .uri(URI.create(pageUrl))
                        .header("Authorization", "Bearer " + token)
                        .GET());
                if (response.statusCode() != 200) break;

                Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
                if (!(result.get("code") instanceof Number n) || n.intValue() != 0) {
                    log.debug("[feishu] chat members API error for {}: code={}, msg={}",
                            chatId, result.get("code"), result.get("msg"));
                    break;
                }
                Map<String, Object> data = (Map<String, Object>) result.get("data");
                if (data == null) break;

                Object itemsObj = data.get("items");
                if (itemsObj instanceof java.util.List<?> items) {
                    for (Object item : items) {
                        if (!(item instanceof Map<?, ?> member)) continue;
                        Object memberId = member.get("member_id");
                        Object name = member.get("name");
                        if (openId.equals(memberId) && name instanceof String s && !s.isBlank()) {
                            log.info("[feishu] getGroupNameByOpenId OK: {} -> {} (chat={})", openId, s, chatId);
                            return s.trim();
                        }
                    }
                }
                Object hasMore = data.get("has_more");
                pageToken = data.get("page_token") instanceof String s ? s : null;
                if (!Boolean.TRUE.equals(hasMore) || pageToken == null) break;
            }
        } catch (Exception e) {
            log.debug("[feishu] getGroupNameByOpenId failed for {}/{}: {}",
                    chatId, openId, e.getMessage());
        }
        return null;
    }

    // ==================== 引用消息上下文 ====================

    /** 引用消息内容缓存：parent_message_id → 文本摘要（避免同一条引用反复拉 API） */
    private final ConcurrentHashMap<String, String> quotedMessageCache = new ConcurrentHashMap<>();
    private static final int QUOTED_CACHE_MAX = 200;

    /**
     * 飞书对部分富文本/卡片消息只返回客户端降级文案；它不是用户真正引用的正文，
     * 必须识别后丢弃，否则会把“请升级客户端”当成引用内容注入 prompt。
     */
    private static final List<String> QUOTED_PLACEHOLDER_MARKERS = List.of(
            "请升级至最新版本客户端", "请升级到最新版本客户端",
            "升级至最新版本客户端", "升级到最新版本客户端");

    /**
     * 拉取被引用消息的文本摘要。
     * <p>
     * GET /open-apis/im/v1/messages/{message_id} 返回 items[0]，body.content 是一段 JSON 字符串，
     * 形如 {"text": "..."} 或 post 富文本。我们只取一个简短文本表示，给 agent 当上下文用，
     * 不还原完整富文本/媒体（成本高且 prompt 容易冗余）。
     */
    @SuppressWarnings("unchecked")
    private String fetchQuotedMessageText(String parentMessageId) {
        String cached = quotedMessageCache.get(parentMessageId);
        if (cached != null) return cached;

        try {
            ensureTokenValid();
            HttpResponse<String> response = sendApi("quoted_message", token -> HttpRequest.newBuilder()
                    .uri(URI.create(getApiBaseUrl() + "/open-apis/im/v1/messages/" + parentMessageId))
                    .header("Authorization", "Bearer " + token)
                    .GET());
            if (response.statusCode() != 200) {
                log.debug("[feishu] Fetch quoted message failed: status={}", response.statusCode());
                return null;
            }
            Map<String, Object> result = objectMapper.readValue(response.body(), Map.class);
            Integer code = result.get("code") instanceof Number n ? n.intValue() : null;
            if (code == null || code != 0) {
                log.debug("[feishu] Fetch quoted message API error: code={}, msg={}", code, result.get("msg"));
                return null;
            }
            Map<String, Object> data = (Map<String, Object>) result.get("data");
            if (data == null) return null;
            List<Map<String, Object>> items = (List<Map<String, Object>>) data.get("items");
            if (items == null || items.isEmpty()) return null;
            Map<String, Object> item = items.get(0);
            String msgType = (String) item.get("msg_type");
            Map<String, Object> body = (Map<String, Object>) item.get("body");
            if (body == null) return null;
            String contentJson = (String) body.get("content");
            String contentPreview = contentJson == null ? null
                    : contentJson.length() > 200 ? contentJson.substring(0, 200) + "…" : contentJson;
            log.debug("[feishu] Fetch quoted message: parentId={}, msgType={}, content={}",
                    parentMessageId, msgType, contentPreview);
            String summary = summarizeQuotedContent(msgType, contentJson);

            if (summary != null && !summary.isBlank()) {
                if (quotedMessageCache.size() >= QUOTED_CACHE_MAX) {
                    int toRemove = quotedMessageCache.size() / 2;
                    var iter = quotedMessageCache.keySet().iterator();
                    while (iter.hasNext() && toRemove > 0) {
                        iter.next(); iter.remove(); toRemove--;
                    }
                }
                quotedMessageCache.put(parentMessageId, summary);
            }
            return summary;
        } catch (Exception e) {
            log.debug("[feishu] fetchQuotedMessageText failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 把引用消息的 body.content 折叠成一个简短文本表示，控制 prompt 注入大小。
     * 长文本截断到 200 字符以内；post 取所有文本片段；图片/文件给类型占位。
     * 飞书对富文本/卡片可能只返回“请升级客户端”降级文案，不能当成引用正文。
     */
    @SuppressWarnings("unchecked")
    private String summarizeQuotedContent(String msgType, String contentJson) {
        if (contentJson == null) return null;
        try {
            Map<String, Object> obj = objectMapper.readValue(contentJson, Map.class);
            String text = switch (msgType != null ? msgType : "") {
                case "text" -> (String) obj.get("text");
                case "image" -> "[图片]";
                case "file" -> "[文件: " + obj.getOrDefault("file_name", "") + "]";
                case "audio" -> "[音频]";
                case "media" -> "[视频]";
                case "post" -> extractPostText(obj);
                case "interactive" -> extractInteractiveCardText(obj);
                default -> "[" + msgType + "]";
            };
            if (isQuotedPlaceholder(text)) {
                String type = msgType == null || msgType.isBlank() ? "未知" : msgType;
                return "[" + type + " 消息，飞书接口未返回正文]";
            }
            text = text.trim();
            if (text.length() > 200) text = text.substring(0, 200) + "…";
            return text;
        } catch (Exception e) {
            return null;
        }
    }

    /** 判断是否是飞书接口返回的客户端升级降级文案（空白也视为无正文）。 */
    private static boolean isQuotedPlaceholder(String text) {
        if (text == null) return true;
        String normalized = text.replaceAll("\\s+", "");
        if (normalized.isEmpty()) return true;
        for (String marker : QUOTED_PLACEHOLDER_MARKERS) {
            if (normalized.contains(marker.replaceAll("\\s+", ""))) return true;
        }
        return false;
    }

    /**
     * post 结构：{"zh_cn": {"title": "...", "content": [[{tag:text, text:"..."}], ...]}}
     * 收集第一个语种的所有 text / a 标签文本；跳过飞书降级文案，避免第一条占位把真实内容挡住。
     */
    @SuppressWarnings("unchecked")
    private String extractPostText(Map<String, Object> postObj) {
        for (Object langValue : postObj.values()) {
            if (!(langValue instanceof Map<?, ?> lang)) continue;
            Map<String, Object> langMap = (Map<String, Object>) lang;
            String title = (String) langMap.get("title");
            List<List<Map<String, Object>>> content = (List<List<Map<String, Object>>>) langMap.get("content");
            StringBuilder sb = new StringBuilder();
            if (title != null && !isQuotedPlaceholder(title)) {
                sb.append(title.trim()).append("：");
            }
            if (content != null) {
                for (var paragraph : content) {
                    for (var inline : paragraph) {
                        Object raw = inline.get("text");
                        if (!(raw instanceof String s) || isQuotedPlaceholder(s)) continue;
                        String value = s.trim();
                        if (value.isEmpty()) continue;
                        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '：') sb.append(' ');
                        sb.append(value);
                    }
                }
            }
            String result = sb.toString().trim();
            return result.isEmpty() ? null : result;
        }
        return null;
    }

    /**
     * 提取 interactive 卡片消息的正文摘要。
     * <p>
     * 递归收集卡片 JSON 中的文本字段（content / text / title / subtitle / name / description / summary），
     * 兼容以下形态：
     * <ul>
     *   <li>schema 2.0 卡片：{@code {"schema":"2.0","body":{"elements":[{"tag":"markdown","content":"..."}]}}}</li>
     *   <li>模板卡片：{@code {"type":"template","data":{...}}}</li>
     *   <li>div / column 嵌套元素里的 {@code text.fields[].content}、{@code tag:"lark_md"} 等结构</li>
     *   <li>{@code config.summary.content} 兜底</li>
     * </ul>
     * 取不到任何文本时返回 "[卡片消息]" 占位。
     */
    private String extractInteractiveCardText(Map<String, Object> cardObj) {
        try {
            StringBuilder sb = new StringBuilder();
            collectCardTexts(cardObj, sb);
            if (sb.length() > 0) {
                return sb.toString();
            }
        } catch (Exception e) {
            log.debug("[feishu] parse interactive card failed: {}", e.getMessage());
        }
        return "[卡片消息]";
    }

    /** 递归遍历卡片 JSON，收集可显示的文本字段。 */
    private void collectCardTexts(Object node, StringBuilder sb) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = entry.getKey() == null ? "" : String.valueOf(entry.getKey());
                Object value = entry.getValue();
                if (isCardTextKey(key)) {
                    String text = stringifyCardText(value);
                    if (text != null && !isQuotedPlaceholder(text)) {
                        text = text.trim();
                        if (!text.isEmpty()) {
                            if (sb.length() > 0) sb.append("\n");
                            sb.append(text);
                            continue;
                        }
                    }
                }
                if (value instanceof Map || value instanceof List) {
                    collectCardTexts(value, sb);
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) {
                collectCardTexts(item, sb);
            }
        }
    }

    private boolean isCardTextKey(String key) {
        return "content".equals(key) || "text".equals(key) || "title".equals(key)
                || "subtitle".equals(key) || "name".equals(key) || "description".equals(key)
                || "summary".equals(key);
    }

    /** 把文本字段的值转成字符串：支持纯字符串，以及 {"tag":"lark_md","content":"..."} 这类对象。 */
    private String stringifyCardText(Object value) {
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof Map<?, ?> map) {
            Object content = map.get("content");
            if (content instanceof String s) return s;
            Object text = map.get("text");
            if (text instanceof String s) return s;
        }
        return null;
    }

    // ==================== 会话 ID ====================

    /**
     * 生成会话标识后缀。
     * <ul>
     *   <li>群聊：直接使用完整 {@code chatId}（全局唯一）。旧实现用 {@code {appId后4}_{chatId后8}}
     *       截断后缀，不同群的 {@code chatId} 后 8 位可能相同 → 会话串台。改用完整 chatId 消除碰撞。
     *       存量旧会话不重写，由 {@link #resolveGroupSessionSuffix} 做读时别名回退。</li>
     *   <li>私聊：保持原状（取 {@code openId} 后 12 位）。注意私聊路径下该后缀实际不参与
     *       conversationId——{@link #buildConversationId} 对 DM 直接用完整 {@code senderOpenId}，
     *       故私聊会话 ID 不受本次改动影响。</li>
     * </ul>
     */
    private String generateShortSessionSuffix(String chatId, String openId, boolean isGroup) {
        if (isGroup && chatId != null) {
            return chatId;
        }
        if (openId != null) {
            return openId.length() >= 12 ? openId.substring(openId.length() - 12) : openId;
        }
        if (chatId != null) {
            return chatId.length() >= 12 ? chatId.substring(chatId.length() - 12) : chatId;
        }
        return null;
    }

    /**
     * 旧群会话后缀算法：{@code {appId后4}_{chatId后8}}。仅用于读时别名回退——
     * 在不重写存量行的前提下，让升级前已存在的群会话沿用旧 conversationId 无缝延续。
     */
    // Package-private for testing.
    String legacyGroupSuffix(String chatId) {
        if (chatId == null) return null;
        String appId = getConfigString("app_id", "");
        String appSuffix = appId.length() >= 4 ? appId.substring(appId.length() - 4) : appId;
        String chatSuffix = chatId.length() >= 8 ? chatId.substring(chatId.length() - 8) : chatId;
        return appSuffix + "_" + chatSuffix;
    }

    /**
     * 群会话后缀的读时别名回退（不重写存量）：
     * <ul>
     *   <li>新群（两个 key 都无会话）→ 用完整 chatId 的 canonical key；</li>
     *   <li>已迁移群（canonical key 已有会话）→ 用 canonical；</li>
     *   <li>存量群（canonical 无、legacy 有）→ 沿用 legacy key，历史无缝延续。</li>
     * </ul>
     */
    // Package-private for testing.
    String resolveGroupSessionSuffix(String chatId) {
        String canonical = chatId;
        String legacy = legacyGroupSuffix(chatId);
        if (legacy == null || legacy.equals(canonical)) return canonical;
        boolean canonicalExists = messageRouter.conversationExists(CHANNEL_TYPE + ":" + canonical);
        boolean legacyExists = !canonicalExists
                && messageRouter.conversationExists(CHANNEL_TYPE + ":" + legacy);
        String picked = pickGroupSessionSuffix(canonical, legacy, canonicalExists, legacyExists);
        if (picked.equals(legacy)) {
            log.info("[feishu] Reusing legacy group session id for chat={} (read-time alias, no migration write)", chatId);
        }
        return picked;
    }

    /** Package-private for testing: 纯选择逻辑——存量 legacy 会话存在且尚未迁移时沿用 legacy，否则用 canonical。 */
    static String pickGroupSessionSuffix(String canonical, String legacy,
                                         boolean canonicalExists, boolean legacyExists) {
        if (!canonicalExists && legacyExists) return legacy;
        return canonical;
    }

    /**
     * Compute the conversationId that {@link ChannelMessageRouter} would
     * derive for this chat, so we can save inbound files to the matching
     * {@code data/chat-uploads/} directory.
     *
     * <p>The router derives the id from the routed {@link ChannelMessage},
     * whose {@code chatId} is {@code (isGroup ? shortSuffix : null)} and whose
     * {@code senderId} is the full open id. Mirror that exactly:
     * {@code groups → feishu:{shortSuffix}}, {@code DMs → feishu:{senderOpenId}}.
     */
    static String buildConversationId(String shortSuffix, String senderOpenId, boolean isGroup,
                                      Long channelId) {
        // The routed ChannelMessage carries chatId = (isGroup ? shortSuffix : null);
        // the router then falls back to senderId when that chatId is null. Mirror both
        // steps so the storage id matches the runtime id in every case (including the
        // degenerate group-with-no-suffix path).
        String routedChatId = isGroup ? shortSuffix : null;
        String identifier = routedChatId != null ? routedChatId : senderOpenId;
        if (identifier == null) {
            return null;
        }
        // Mirror ChannelMessageRouter#buildConversationId: scope the id by channelId so
        // the same sender on two workspaces' feishu channels never shares a conversation.
        return channelId != null
                ? CHANNEL_TYPE + ":" + channelId + ":" + identifier
                : CHANNEL_TYPE + ":" + identifier;
    }

    // ==================== Per-chat recent file cache ====================

    /**
     * Download an inbound file message and cache its metadata in the
     * per-chat recent-file cache. The file is saved to
     * {@code data/chat-uploads/{conversationId}/} so existing tools
     * ({@code ReadFileTool}, {@code DocumentExtractTool}) can find it
     * via {@code ChatUploadResolver}, and it gets cleaned up when the
     * conversation is deleted.
     *
     * @return absolute path of the staged {@code data/chat-uploads/} copy, or
     *         {@code null} when nothing was cached (unsupported type, missing
     *         file key, download failure). Callers stamp this path onto the
     *         current-message content part so the path surfaced to the LLM is
     *         resolver-reachable instead of the sandbox-external media path.
     */
    private String cacheRecentFile(String messageId, String messageType, String contentStr,
                                  String conversationId) {
        try {
            log.info("[feishu] cacheRecentFile: type={}, conversationId={}, messageId={}", messageType, conversationId, messageId);
            Map<String, Object> contentObj = objectMapper.readValue(contentStr, Map.class);

            String fileKey = null;
            String fileName = null;
            String type; // SDK type: "image" or "file"

            switch (messageType) {
                case "image" -> {
                    fileKey = (String) contentObj.get("image_key");
                    type = "image";
                }
                case "file" -> {
                    fileKey = (String) contentObj.get("file_key");
                    fileName = (String) contentObj.get("file_name");
                    type = "file";
                }
                case "audio" -> {
                    fileKey = (String) contentObj.get("file_key");
                    type = "file";
                }
                case "media" -> {
                    fileKey = (String) contentObj.get("file_key");
                    fileName = (String) contentObj.get("file_name");
                    type = "file";
                }
                default -> {
                    return null;
                }
            }

            if (fileKey == null) return null;

            // Download file bytes
            DownloadedResource dl = "image".equals(messageType)
                    ? maybeDownloadImage(messageId, fileKey)
                    : maybeDownloadResource(messageId, fileKey, type, fileName);
            if (dl == null) return null;

            // Save under the workspace/agent-aware upload root ({convId}/ subdir,
            // plus the per-day sub-directory when date folders are enabled).
            // The id is sanitized for the path segment — IM ids like "feishu:xxx"
            // carry a ':' that is illegal in a Windows filename.
            Path uploadDir = (chatUploadLocationResolver != null)
                    ? chatUploadLocationResolver.resolveWriteDir(conversationId)
                    : chatUploadsRoot.resolve(ChatUploadLocationResolver.sanitizeSegment(conversationId));
            Files.createDirectories(uploadDir);
            String rawName = (dl.fileName() != null && !dl.fileName().isBlank())
                    ? dl.fileName() : fileKey;
            String safeName = Path.of(rawName).getFileName().toString()
                    .replaceAll("[^a-zA-Z0-9._-]", "_");
            if (safeName.isBlank()) safeName = "file";
            String storedName = System.currentTimeMillis() + "_" + safeName;
            Path dest = uploadDir.resolve(storedName);
            Files.copy(Path.of(dl.path()), dest, StandardCopyOption.REPLACE_EXISTING);

            String contentType = dl.contentType() != null ? dl.contentType() : "application/octet-stream";
            RecentFileEntry entry = new RecentFileEntry(safeName, dest.toAbsolutePath().toString(),
                    dl.fileUrl(), contentType);

            // Append to per-conversation cache (cap at RECENT_FILE_MAX_PER_CHAT)
            recentFileCache.asMap().compute(conversationId, (k, existing) -> {
                List<RecentFileEntry> list = existing != null ? new ArrayList<>(existing) : new ArrayList<>();
                list.add(entry);
                if (list.size() > RECENT_FILE_MAX_PER_CHAT) {
                    list = list.subList(list.size() - RECENT_FILE_MAX_PER_CHAT, list.size());
                }
                return list;
            });

            log.info("[feishu] Cached recent file for conversation={}: {} ({} bytes, {})",
                    conversationId, entry.fileName(), Files.size(dest), contentType);

            return dest.toAbsolutePath().toString();
        } catch (Exception e) {
            log.warn("[feishu] Failed to cache recent file for conversation={}: {}", conversationId, e.getMessage(), e);
            return null;
        }
    }

    /**
     * Inject recent files from the per-chat cache into the current
     * message's content parts, so the agent can see files that were
     * sent earlier in the same conversation.
     *
     * @return updated textContent with file descriptions appended
     */
    // Package-private for testing.
    String injectRecentFiles(String conversationId, List<MessageContentPart> parts, String textContent) {
        List<RecentFileEntry> recent = recentFileCache.getIfPresent(conversationId);
        if (recent == null || recent.isEmpty()) {
            // Fallback: scan data/chat-uploads/{conversationId}/ on disk.
            // Survives process restart / Caffeine TTL expiry / GC eviction.
            recent = loadRecentFilesFromDisk(conversationId);
            if (recent.isEmpty()) return textContent;
            log.info("[feishu] injectRecentFiles: cache miss, recovered {} file(s) from disk for conversation={}",
                    recent.size(), conversationId);
        }

        // Collect paths already in parts to avoid duplicates
        Set<String> existingPaths = new java.util.HashSet<>();
        for (MessageContentPart p : parts) {
            if (p != null && p.getPath() != null) existingPaths.add(p.getPath());
        }

        StringBuilder text = new StringBuilder(textContent != null ? textContent : "");
        for (RecentFileEntry entry : recent) {
            if (existingPaths.contains(entry.path())) continue;

            MessageContentPart part = new MessageContentPart();
            if (entry.contentType() != null && entry.contentType().startsWith("image/")) {
                part.setType("image");
            } else {
                part.setType("file");
            }
            part.setFileName(entry.fileName());
            part.setPath(entry.path());
            if (entry.fileUrl() != null) part.setFileUrl(entry.fileUrl());
            part.setContentType(entry.contentType());
            parts.add(part);

            if (!text.isEmpty()) text.append('\n');
            text.append("[用户发送了文件: ").append(entry.fileName()).append("]");
        }
        return text.toString();
    }

    /**
     * Scan the conversation's upload dir(s) on disk and return the most recent
     * files as {@link RecentFileEntry}s. Used as a fallback when the in-memory
     * Caffeine cache has been evicted (process restart, TTL expiry, GC pressure)
     * but the staged copies are still on disk. Probes every candidate root
     * (workspace-scoped + legacy default) so files written before the
     * workspace-aware relocation are still found.
     */
    private List<RecentFileEntry> loadRecentFilesFromDisk(String conversationId) {
        long cutoff = System.currentTimeMillis() - RECENT_FILE_TTL_MINUTES * 60_000L;
        List<RecentFileEntry> merged = new java.util.ArrayList<>();
        for (Path dir : candidateChatUploadDirs(conversationId)) {
            // Scan the flat conversation dir plus each yyyy-MM-dd sub-directory
            // so staged copies written under either layout are recovered.
            for (Path scanDir : ChatUploadLocationResolver.dateScanDirs(dir)) {
                merged.addAll(loadRecentFilesFromDisk(scanDir, cutoff));
            }
        }
        return merged;
    }

    /**
     * Package-private for testing: explicit {@code dir} and {@code cutoffMs} make the
     * test deterministic without temp-directory path construction or time mocking.
     * Production callers go through {@link #loadRecentFilesFromDisk(String)}.
     */
    List<RecentFileEntry> loadRecentFilesFromDisk(Path dir, long cutoffMs) {
        if (!Files.isDirectory(dir)) return List.of();
        try (var stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        try {
                            return Files.getLastModifiedTime(p).toMillis() >= cutoffMs;
                        } catch (Exception e) {
                            return true;
                        }
                    })
                    .sorted((a, b) -> {
                        try {
                            return Long.compare(
                                    Files.getLastModifiedTime(b).toMillis(),
                                    Files.getLastModifiedTime(a).toMillis());
                        } catch (Exception e) {
                            return 0;
                        }
                    })
                    .limit(RECENT_FILE_MAX_PER_CHAT)
                    .map(p -> {
                        String fileName = p.getFileName().toString();
                        // Strip timestamp prefix (e.g. "1777391026594_report.pdf" → "report.pdf")
                        int sep = fileName.indexOf('_');
                        String display = (sep > 0 && sep < 20) ? fileName.substring(sep + 1) : fileName;
                        String contentType = guessContentType(p);
                        return new RecentFileEntry(display, p.toAbsolutePath().toString(), null, contentType);
                    })
                    .toList();
        } catch (Exception e) {
            // warn (not debug): a failed disk scan silently drops recovered files, which
            // reproduces the exact "bot can't see the file" symptom this fallback fixes.
            log.warn("[feishu] Failed to scan disk for recent files in {}: {}", dir, e.getMessage(), e);
            return List.of();
        }
    }

    /** Best-effort content type from file extension. */
    private static String guessContentType(Path p) {
        String name = p.getFileName().toString().toLowerCase();
        if (name.endsWith(".pdf")) return "application/pdf";
        if (name.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (name.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (name.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (name.endsWith(".doc")) return "application/msword";
        if (name.endsWith(".xls")) return "application/vnd.ms-excel";
        if (name.endsWith(".ppt")) return "application/vnd.ms-powerpoint";
        if (name.endsWith(".txt")) return "text/plain";
        if (name.endsWith(".csv")) return "text/csv";
        if (name.endsWith(".json")) return "application/json";
        if (name.endsWith(".xml")) return "application/xml";
        if (name.endsWith(".md")) return "text/markdown";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".gif")) return "image/gif";
        if (name.endsWith(".webp")) return "image/webp";
        if (name.endsWith(".mp3")) return "audio/mpeg";
        if (name.endsWith(".ogg")) return "audio/ogg";
        if (name.endsWith(".opus")) return "audio/opus";
        if (name.endsWith(".wav")) return "audio/wav";
        if (name.endsWith(".mp4")) return "video/mp4";
        if (name.endsWith(".mov")) return "video/quicktime";
        if (name.endsWith(".zip")) return "application/zip";
        if (name.endsWith(".rar")) return "application/x-rar-compressed";
        if (name.endsWith(".7z")) return "application/x-7z-compressed";
        return "application/octet-stream";
    }

    // ==================== 消息内容解析 ====================

    /**
     * 解析飞书消息内容为 contentParts
     *
     * @param messageId        消息 ID（用于媒体下载）
     * @param messageType      消息类型
     * @param contentStr       消息内容 JSON 字符串
     * @param parts            输出的 content parts
     * @param stagedUploadPath {@code cacheRecentFile} 复制到 {@code data/chat-uploads/}
     *                         的绝对路径（可空）。非空时覆盖各附件 part 的 path，使其指向
     *                         沙箱可达（经 {@code ChatUploadResolver}）的那一份，而不是
     *                         沙箱外的 {@code ~/.aiworker/media/} 路径。
     * @param mentionNames     本次事件 mentions 里的真名映射
     * @return 纯文本摘要
     */
    @SuppressWarnings("unchecked")
    private String extractContentParts(String messageId, String messageType, String contentStr,
                                        List<MessageContentPart> parts, String stagedUploadPath,
                                        FeishuMentionNames mentionNames) {
        if (contentStr == null) return null;

        try {
            Map<String, Object> contentObj = objectMapper.readValue(contentStr, Map.class);

            return switch (messageType) {
                case "text" -> {
                    String text = (String) contentObj.get("text");
                    if (text != null && mentionNames != null) {
                        text = mentionNames.stripMentionPlaceholders(text);
                    }
                    if (text != null && !text.isBlank()) {
                        parts.add(MessageContentPart.text(text));
                    }
                    yield text;
                }
                case "post" -> {
                    yield parsePostContent(messageId, contentObj, parts, mentionNames);
                }
                case "image" -> {
                    String imageKey = (String) contentObj.get("image_key");
                    if (imageKey != null) {
                        // Images need bytes for vision: the Feishu CDN URL
                        // requires tenant_access_token, so a downstream vision
                        // tool that only sees image_key cannot fetch the
                        // image. Default-on for images (separate from the
                        // file/audio/video gate) so vision works out of the
                        // box; admins can opt out with feishu_image_download_enabled=false.
                        DownloadedResource dl = maybeDownloadImage(messageId, imageKey);
                        MessageContentPart part = MessageContentPart.image(imageKey, null);
                        applyDownload(part, dl);
                        if (stagedUploadPath != null) part.setPath(stagedUploadPath);
                        parts.add(part);
                    }
                    yield "[图片]";
                }
                case "file" -> {
                    String fileKey = (String) contentObj.get("file_key");
                    String fileName = (String) contentObj.get("file_name");
                    if (fileKey != null) {
                        DownloadedResource dl = maybeDownloadResource(messageId, fileKey, "file", fileName);
                        MessageContentPart part = MessageContentPart.file(fileKey, fileName, null);
                        applyDownload(part, dl);
                        if (stagedUploadPath != null) part.setPath(stagedUploadPath);
                        parts.add(part);
                    }
                    yield "[文件: " + (fileName != null ? fileName : "") + "]";
                }
                case "audio" -> {
                    String fileKey = (String) contentObj.get("file_key");
                    if (fileKey != null) {
                        // Feishu voice messages are always opus (no extension on the
                        // wire) — give downloadResource the hint so the on-disk file
                        // ends in .opus and SttService gets a usable MIME for routing.
                        DownloadedResource dl = maybeDownloadResource(messageId, fileKey, "file", "voice.opus");
                        MessageContentPart part = MessageContentPart.audio(fileKey, null);
                        applyDownload(part, dl);
                        if (stagedUploadPath != null) part.setPath(stagedUploadPath);
                        // STT hop: inject the transcript as a sibling text part BEFORE
                        // the audio part so ChannelMessageRouter.buildPromptFromParts
                        // sees real content instead of just "[音频]". WeCom / DingTalk
                        // skip this step because their webhooks already include ASR
                        // text; Feishu does not.
                        String transcript = transcribeInboundAudio(dl);
                        if (transcript != null && !transcript.isBlank()) {
                            parts.add(MessageContentPart.text(transcript));
                        }
                        parts.add(part);
                    }
                    yield "[音频]";
                }
                case "media" -> {
                    String fileKey = (String) contentObj.get("file_key");
                    String fileName = (String) contentObj.get("file_name");
                    if (fileKey != null) {
                        DownloadedResource dl = maybeDownloadResource(messageId, fileKey, "file", fileName);
                        MessageContentPart part = MessageContentPart.video(fileKey, fileName);
                        applyDownload(part, dl);
                        if (stagedUploadPath != null) part.setPath(stagedUploadPath);
                        parts.add(part);
                    }
                    yield "[视频]";
                }
                default -> {
                    parts.add(MessageContentPart.text("[" + messageType + " 消息]"));
                    yield "[" + messageType + " 消息暂不支持处理]";
                }
            };
        } catch (Exception e) {
            log.warn("[feishu] Failed to parse message content: {}", e.getMessage());
            String fallback = contentStr;
            if (mentionNames != null) fallback = mentionNames.stripMentionPlaceholders(fallback);
            parts.add(MessageContentPart.text(fallback));
            return fallback;
        }
    }

    // ==================== Post 富文本解析 ====================

    /**
     * 解析飞书 post 富文本消息
     * <p>
     * 飞书 post 结构：
     * <pre>
     * {
     *   "zh_cn": {
     *     "title": "标题",
     *     "content": [                   ← 段落数组
     *       [                            ← 每个段落是行内元素数组
     *         {"tag": "text", "text": "内容"},
     *         {"tag": "a", "text": "链接", "href": "url"},
     *         {"tag": "at", "user_name": "名字", "user_id": "id"},
     *         {"tag": "img", "image_key": "key"},
     *         {"tag": "media", "file_key": "key"},
     *         {"tag": "code_block", "text": "code"},
     *         {"tag": "md", "text": "markdown"}
     *       ]
     *     ]
     *   }
     * }
     * </pre>
     */
    @SuppressWarnings("unchecked")
    private String parsePostContent(String messageId, Map<String, Object> contentObj,
                                     List<MessageContentPart> parts, FeishuMentionNames mentionNames) {
        // 取 zh_cn 或第一个可用的 locale 分支
        Map<String, Object> localeBranch = (Map<String, Object>) contentObj.get("zh_cn");
        if (localeBranch == null) {
            localeBranch = (Map<String, Object>) contentObj.get("en_us");
        }
        if (localeBranch == null && !contentObj.isEmpty()) {
            // 取第一个 locale
            for (Object val : contentObj.values()) {
                if (val instanceof Map) {
                    localeBranch = (Map<String, Object>) val;
                    break;
                }
            }
        }
        if (localeBranch == null) {
            return null;
        }

        StringBuilder text = new StringBuilder();

        // 标题
        String title = (String) localeBranch.get("title");
        if (title != null && !title.isBlank()) {
            text.append(title).append("\n");
        }

        // 段落内容
        List<List<Map<String, Object>>> paragraphs =
                (List<List<Map<String, Object>>>) localeBranch.get("content");
        if (paragraphs == null) return text.toString().trim();

        // Same default-on behaviour as the standalone file/audio/video branch — see maybeDownloadResource.
        boolean mediaDownload = getConfigBoolean("media_download_enabled", true);

        for (int i = 0; i < paragraphs.size(); i++) {
            List<Map<String, Object>> paragraph = paragraphs.get(i);
            if (paragraph == null) continue;

            for (Map<String, Object> element : paragraph) {
                String tag = (String) element.get("tag");
                if (tag == null) continue;

                switch (tag) {
                    case "text" -> {
                        String t = (String) element.get("text");
                        if (t != null) text.append(t);
                    }
                    case "code_block", "md" -> {
                        String t = (String) element.get("text");
                        if (t != null) text.append(t);
                    }
                    case "a" -> {
                        String linkText = (String) element.get("text");
                        String href = (String) element.get("href");
                        if (linkText != null && href != null) {
                            text.append("[").append(linkText).append("](").append(href).append(")");
                        } else if (linkText != null) {
                            text.append(linkText);
                        } else if (href != null) {
                            text.append(href);
                        }
                    }
                    case "at" -> {
                        String userName = (String) element.get("user_name");
                        String userId = (String) element.get("user_id");
                        String displayName = mentionNames != null
                                ? mentionNames.resolvePostAt(userName, userId)
                                : (userName != null && !userName.isBlank() ? userName : userId);
                        if (displayName != null && !displayName.isBlank()) {
                            text.append("@").append(displayName.startsWith("@")
                                    ? displayName.substring(1) : displayName);
                        }
                    }
                    case "img" -> {
                        String imageKey = (String) element.get("image_key");
                        if (imageKey != null) {
                            // Same reasoning as the standalone image case: vision
                            // pipelines need bytes; image_key alone is opaque.
                            DownloadedResource dl = maybeDownloadImage(messageId, imageKey);
                            MessageContentPart imgPart = MessageContentPart.image(imageKey, null);
                            applyDownload(imgPart, dl);
                            parts.add(imgPart);
                            text.append("[图片]");
                        }
                    }
                    case "media" -> {
                        String fileKey = (String) element.get("file_key");
                        if (fileKey != null) {
                            DownloadedResource dl = mediaDownload
                                    ? maybeDownloadResource(messageId, fileKey, "file", null)
                                    : null;
                            MessageContentPart mediaPart = MessageContentPart.file(fileKey, null, null);
                            applyDownload(mediaPart, dl);
                            parts.add(mediaPart);
                            text.append("[媒体]");
                        }
                    }
                    default -> {
                        String t = (String) element.get("text");
                        if (t != null) text.append(t);
                    }
                }
            }

            // 段落间用换行分隔
            if (i < paragraphs.size() - 1) {
                text.append("\n");
            }
        }

        String result = text.toString().trim();
        if (!result.isEmpty()) {
            parts.add(0, MessageContentPart.text(result));
        }
        return result.isEmpty() ? null : result;
    }

    // ==================== Inbound media download ====================

    /**
     * Result of a successful inbound-resource download.
     *
     * @param path        absolute path on disk under
     *                    {@code ~/.aiworker/media/feishu/} — fed to
     *                    {@link MessageContentPart#setPath(String)} so
     *                    vision / file-reading tools can consume bytes
     * @param fileUrl     {@code /api/v1/files/generated/{id}} URL backed
     *                    by {@link com.aiworker.tool.document.GeneratedFileCache}
     *                    (10-min TTL) so the admin UI and conversation
     *                    memory can render the file without a tenant
     *                    token; {@code null} when the cache wasn't wired
     *                    in (e.g. legacy tests)
     * @param fileName    server-side filename (extension inferred from
     *                    content-type, falls back to {@code fileNameHint}
     *                    or the SDK-returned name)
     * @param contentType MIME type from the download response headers
     */
    // Package-private for unit tests — pin the field copy contract.
    record DownloadedResource(String path, String fileUrl,
                              String fileName, String contentType) {}

    /**
     * Download a {@code file} / {@code audio} / {@code video} inbound
     * resource, but only when the per-channel
     * {@code media_download_enabled} flag is on. Default is now <b>true</b>
     * so a user uploading a file to the bot lands as a real file the
     * agent can read — set it to {@code false} on the channel config to
     * opt out (e.g. tighter privacy, no disk usage).
     *
     * <p>Mirrors the WeCom / DingTalk pattern: text-only adapters dropping
     * file bytes was the "did you receive my doc?" gap reported in
     * production.
     */
    private DownloadedResource maybeDownloadResource(String messageId, String fileKey, String type, String fileNameHint) {
        if (!getConfigBoolean("media_download_enabled", true)) {
            return null;
        }
        return downloadResource(messageId, fileKey, type, fileNameHint);
    }

    /**
     * Image-specific download: default ON so the vision/STT pipeline
     * downstream actually has bytes to analyze. Without the local file,
     * vision providers see only an opaque {@code image_key} and the
     * Feishu CDN URL needs tenant_access_token to fetch — neither of
     * which the model can resolve. Admins who want to suppress image
     * downloads (e.g. tighter privacy, no disk usage) can set
     * {@code feishu_image_download_enabled=false} on the channel config.
     */
    private DownloadedResource maybeDownloadImage(String messageId, String imageKey) {
        if (!getConfigBoolean("feishu_image_download_enabled", true)) {
            return null;
        }
        return downloadResource(messageId, imageKey, "image", null);
    }

    /**
     * Copy a {@link DownloadedResource}'s fields onto a
     * {@link MessageContentPart}. {@code null} input is a no-op so the
     * caller can keep the part as a bare {@code file_key} placeholder
     * when download was disabled / failed.
     */
    /**
     * Read the downloaded audio bytes from disk and run them through
     * {@link com.aiworker.stt.SttService}. Returns the transcribed text, or
     * {@code null} when STT is not wired, disabled, the download didn't
     * produce a usable path, or every provider failed.
     *
     * <p>Best-effort by design — STT failure must not block the agent
     * from seeing the audio part. The user gets the "[音频]" placeholder
     * and any agent that's tooled-up can still investigate.
     */
    // Package-private for unit tests.
    String transcribeInboundAudio(DownloadedResource dl) {
        if (sttService == null || dl == null || dl.path() == null) {
            return null;
        }
        try {
            byte[] audioBytes = Files.readAllBytes(Path.of(dl.path()));
            if (audioBytes.length == 0) {
                log.debug("[feishu-stt] empty audio file at {}, skipping STT", dl.path());
                return null;
            }
            String fileName = dl.fileName() != null ? dl.fileName() : "voice.opus";
            String contentType = dl.contentType() != null ? dl.contentType() : "audio/opus";
            // language=null → SttService falls back to the system-settings
            // UI language hint; works for both Chinese and English without
            // needing per-channel config.
            Map<String, Object> result = sttService.transcribe(
                    audioBytes, fileName, contentType, null);
            if (!Boolean.TRUE.equals(result.get("success"))) {
                log.warn("[feishu-stt] transcription failed: {}", result.get("error"));
                return null;
            }
            String text = (String) result.get("text");
            if (text == null || text.isBlank()) {
                log.debug("[feishu-stt] transcription returned empty text");
                return null;
            }
            log.info("[feishu-stt] transcribed {} bytes → {} chars",
                    audioBytes.length, text.length());
            return text;
        } catch (Exception e) {
            log.warn("[feishu-stt] transcription threw: {}", e.getMessage());
            return null;
        }
    }

    // Package-private for unit tests.
    static void applyDownload(MessageContentPart part, DownloadedResource dl) {
        if (dl == null || part == null) return;
        if (dl.path() != null) part.setPath(dl.path());
        if (dl.fileUrl() != null) part.setFileUrl(dl.fileUrl());
        if (dl.fileName() != null && (part.getFileName() == null || part.getFileName().isBlank())) {
            part.setFileName(dl.fileName());
        }
        if (dl.contentType() != null) part.setContentType(dl.contentType());
    }

    /**
     * Pull an inbound resource (image / file / audio / video) from
     * Feishu and persist it both to disk and (best-effort) to the
     * {@link com.aiworker.tool.document.GeneratedFileCache}.
     *
     * <p>Implementation prefers the official {@code oapi-sdk}
     * ({@code client.im().v1().messageResource().get(...)}) when a
     * {@link FeishuClientFactory} was wired in — gets token refresh,
     * domain switching (feishu / lark), retries, and the same
     * {@code Authorization} contract the rest of the SDK uses for free.
     * Falls back to the legacy hand-rolled {@code HttpClient} path
     * when no factory is available (3-arg legacy ctor / unit tests).
     *
     * @param messageId    Feishu message id ({@code om_…}) — required
     *                     by the resource endpoint to scope the file
     * @param fileKey      resource key ({@code img_…} for images,
     *                     {@code file_…} for everything else)
     * @param type         SDK type discriminator: {@code "image"} for
     *                     images, {@code "file"} for file/audio/video
     * @param fileNameHint optional original filename (used for
     *                     extension inference when the response has no
     *                     useful Content-Type)
     * @return a {@link DownloadedResource} on success, {@code null} on
     *         any failure (logged at debug) — caller treats {@code null}
     *         as "skip, just pass the opaque key through"
     */
    private DownloadedResource downloadResource(String messageId, String fileKey, String type, String fileNameHint) {
        // ---- Prefer SDK path: token refresh, retries, domain handled by the SDK
        if (clientFactory != null && channelEntity != null && channelEntity.getId() != null) {
            try {
                com.lark.oapi.Client client = clientFactory.client(channelEntity.getId());
                com.lark.oapi.service.im.v1.model.GetMessageResourceReq req =
                        com.lark.oapi.service.im.v1.model.GetMessageResourceReq.newBuilder()
                                .messageId(messageId)
                                .fileKey(fileKey)
                                .type(type)
                                .build();
                com.lark.oapi.service.im.v1.model.GetMessageResourceResp resp =
                        client.im().v1().messageResource().get(req);
                if (!resp.success() || resp.getData() == null) {
                    log.debug("[feishu] SDK resource.get failed: code={}, msg={}",
                            resp.getCode(), resp.getMsg());
                    return null;
                }
                byte[] bytes = resp.getData().toByteArray();
                // SDK exposes Content-Disposition's filename via getFileName();
                // prefer it over the hint when present.
                String sdkFileName = resp.getFileName();
                String preferredHint = (sdkFileName != null && !sdkFileName.isBlank())
                        ? sdkFileName : fileNameHint;
                // No Content-Type accessor on GetMessageResourceResp — infer
                // from filename extension (good enough for cache MIME and
                // for vision pipelines that key on extension).
                String contentType = inferMimeFromName(preferredHint);
                return persistAndCache(messageId, fileKey, bytes, preferredHint, contentType);
            } catch (Exception e) {
                log.debug("[feishu] SDK resource.get threw, falling back to raw HTTP: {}", e.getMessage());
                // Fall through to raw HTTP — keeps the inbound path resilient
                // when the SDK is temporarily unhappy (e.g. invalid req shape
                // on a new event type the SDK doesn't yet model).
            }
        }

        // ---- Legacy fallback: hand-rolled HTTP. Kept so the 3-arg ctor
        // and unit tests that don't wire a factory still get bytes.
        try {
            ensureTokenValid();
            String apiBase = getApiBaseUrl();

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiBase + "/open-apis/im/v1/messages/" + messageId
                            + "/resources/" + fileKey + "?type=" + type))
                    .header("Authorization", "Bearer " + tenantAccessToken)
                    .timeout(FEISHU_TRANSFER_TIMEOUT)
                    .GET()
                    .build();

            HttpResponse<InputStream> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofInputStream());

            // BodyHandlers.ofInputStream does NOT auto-close the response body —
            // callers must consume or close it on every path, including non-2xx
            // and early-return-after-content-type. Use try-with-resources around
            // the entire post-send block so failed downloads don't leak file
            // descriptors during sustained traffic.
            try (InputStream is = response.body()) {
                if (response.statusCode() != 200) {
                    log.debug("[feishu] Download resource failed: status={}", response.statusCode());
                    return null;
                }
                String contentType = response.headers().firstValue("Content-Type")
                        .orElse(inferMimeFromName(fileNameHint));
                byte[] bytes = is.readAllBytes();
                return persistAndCache(messageId, fileKey, bytes, fileNameHint, contentType);
            }

        } catch (Exception e) {
            log.debug("[feishu] Download resource failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Write {@code bytes} to {@code ~/.aiworker/media/feishu/} and,
     * if {@link #generatedFileCache} is wired, also push them into the
     * cache so the UI gets a {@code /api/v1/files/generated/{id}} URL.
     * Disk persist is always attempted; cache push is best-effort.
     */
    private DownloadedResource persistAndCache(String messageId, String fileKey,
                                               byte[] bytes, String fileNameHint,
                                               String contentType) throws java.io.IOException {
        Path mediaDir = Path.of(System.getProperty("user.home"), ".aiworker", "media", "feishu");
        Files.createDirectories(mediaDir);

        String safeKey = fileKey.replaceAll("[^a-zA-Z0-9_]", "");
        if (safeKey.isEmpty()) safeKey = "file";

        String ext = extensionFor(contentType, fileNameHint);
        String resolvedFileName = (fileNameHint != null && !fileNameHint.isBlank())
                ? fileNameHint
                : (safeKey + "." + ext);

        Path filePath = mediaDir.resolve(messageId + "_" + safeKey + "." + ext);
        Files.write(filePath, bytes);
        log.debug("[feishu] Downloaded resource to: {} ({} bytes, {})",
                filePath, bytes.length, contentType);

        // Best-effort cache push so the UI / agent can reference the file
        // via a tokenless URL. Failure here doesn't kill the inbound path —
        // the local path on its own is still useful for vision tools.
        String fileUrl = null;
        if (generatedFileCache != null) {
            try {
                String id = generatedFileCache.put(bytes, resolvedFileName, contentType);
                fileUrl = "/api/v1/files/generated/" + id;
            } catch (Exception cacheEx) {
                log.debug("[feishu] cache put failed: {}", cacheEx.getMessage());
            }
        }
        return new DownloadedResource(filePath.toAbsolutePath().toString(),
                fileUrl, resolvedFileName, contentType);
    }

    /** Map content-type / file-name hint to a short extension for the on-disk filename. */
    // Package-private for unit tests.
    static String extensionFor(String contentType, String fileNameHint) {
        if (contentType != null) {
            String ct = contentType.toLowerCase(java.util.Locale.ROOT);
            if (ct.contains("jpeg") || ct.contains("jpg")) return "jpg";
            if (ct.contains("png")) return "png";
            if (ct.contains("gif")) return "gif";
            if (ct.contains("webp")) return "webp";
            if (ct.contains("pdf")) return "pdf";
            if (ct.contains("opus")) return "opus";
            if (ct.contains("mpeg") || ct.contains("mp3")) return "mp3";
            if (ct.contains("mp4")) return "mp4";
            if (ct.contains("wordprocessing") || ct.contains("msword")) return "docx";
            if (ct.contains("spreadsheet") || ct.contains("excel")) return "xlsx";
            if (ct.contains("presentation") || ct.contains("powerpoint")) return "pptx";
        }
        if (fileNameHint != null && fileNameHint.contains(".")) {
            String hint = fileNameHint.substring(fileNameHint.lastIndexOf('.') + 1)
                    .toLowerCase(java.util.Locale.ROOT);
            if (!hint.isBlank()) return hint;
        }
        return "bin";
    }

    /**
     * Best-effort MIME guess from a filename — the SDK download response
     * doesn't expose Content-Type, so we fall back to the extension. Good
     * enough for the cache (used for the {@code Content-Type} header the
     * UI sets when re-serving) and for vision providers (most key on
     * extension anyway).
     */
    // Package-private for unit tests.
    static String inferMimeFromName(String fileName) {
        if (fileName == null) return "application/octet-stream";
        String lower = fileName.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".opus")) return "audio/opus";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (lower.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (lower.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (lower.endsWith(".txt") || lower.endsWith(".md")) return "text/plain";
        return "application/octet-stream";
    }

    // ==================== 消息发送 ====================

    /**
     * Maps a Feishu target identifier to the corresponding
     * {@code receive_id_type} query parameter expected by the Open API.
     * <p>
     * Targets prefixed with {@code "ou_"} are user open_ids; everything else
     * (group chat_ids start with {@code "oc_"}, but any non-{@code ou_} value
     * is treated as a chat_id by default) is sent with
     * {@code receive_id_type=chat_id}. Keeping this routing in one place
     * keeps {@link #sendOneTextChunk}, {@link #sendCard},
     * {@link #sendFeishuMedia} and {@link #proactiveSend} from drifting —
     * silently misrouting the text-fallback after a failed card send to an
     * individual was the previous regression.
     */
    private static String resolveReceiveIdType(String targetId) {
        return targetId != null && targetId.startsWith("ou_") ? "open_id" : "chat_id";
    }

    /**
     * Conservative per-message char ceiling. Feishu's documented limit is on
     * the encoded JSON body (~150KB), but UTF-8 Chinese is 3 bytes/char and
     * JSON escape adds further overhead, so a 4000-char chunk is comfortably
     * under any realistic limit and also gives readable IM chunking instead
     * of one wall of text. Split at paragraph / line boundaries when possible.
     */
    static final int MAX_TEXT_MESSAGE_CHARS = 4000;

    // ==================== StreamingChannelAdapter ====================

    /**
     * Stream consumption strategy:
     * <ul>
     *   <li>{@code card_streaming_enabled=true} (default) + manager wired →
     *       create a {@code cardkit/v1} streaming card, throttle-update its
     *       markdown element on every delta, finalise on completion. The
     *       receiver sees text appearing character-by-character like a
     *       chat-app's typing animation.</li>
     *   <li>Manager missing OR card creation fails OR config opts out →
     *       fall back to {@link #processStreamAsText}: accumulate every
     *       chunk and send one final regular message.</li>
     * </ul>
     */
    @Override
    public String processStream(Flux<StreamDelta> stream, ChannelMessage message, String conversationId) {
        if (!isCardStreamingEnabled() || streamingCardManager == null
                || channelEntity == null) {
            return processStreamAsText(stream, message);
        }

        String receiveId = pickReceiveId(message);
        if (receiveId == null) {
            log.warn("[feishu-stream] No usable receive id on message; falling back to text mode");
            return processStreamAsText(stream, message);
        }
        String receiveIdType = resolveReceiveIdType(receiveId);

        String sessionKey = streamingCardManager.createAndDeliver(
                channelEntity.getId(), receiveIdType, receiveId, null, quoteTargetFor(message));
        if (sessionKey == null) {
            log.info("[feishu-stream] Card create/deliver failed; falling back to text mode");
            return processStreamAsText(stream, message);
        }

        StringBuilder accumulator = new StringBuilder();
        boolean progressEnabled = getConfigBoolean("stream_progress", true);
        FeishuProgressRenderer progress = progressEnabled
                ? new FeishuProgressRenderer(
                        System.currentTimeMillis(),
                        !getConfigBoolean("filter_thinking", true),
                        !getConfigBoolean("filter_tool_messages", true))
                : null;
        ProvisionalContentTracker narrationTracker = progressEnabled
                ? new ProvisionalContentTracker("feishu") : null;
        try {
            stream.doOnNext(delta -> {
                        if (!progressEnabled) {
                            // Legacy answer-only card mode.
                            if (StreamingChannelAdapter.contributesToFinalContent(delta)) {
                                accumulator.append(delta.content());
                                streamingCardManager.appendContent(sessionKey, delta.content(), false);
                            }
                            return;
                        }

                        boolean forceFlush = false;
                        if (delta.isEvent()) {
                            if ("tool_call_completed".equals(delta.eventType())) {
                                narrationTracker.onToolObservation();
                            }
                            forceFlush = progress.onEvent(delta.eventType(), delta.eventData());
                        } else if (delta.segmentOnly()) {
                            String narration = delta.content() != null ? delta.content().trim() : "";
                            if (!narration.isEmpty()) {
                                String publishable = narrationTracker.stageNarration(narration, delta.kind());
                                if (publishable != null) progress.commitNarration(publishable);
                                progress.onPendingNarration(narration);
                                forceFlush = true;
                            }
                        } else {
                            if (delta.thinking() != null) progress.onThinkingDelta(delta.thinking());
                            if (delta.content() != null) {
                                accumulator.append(delta.content());
                                progress.onContentDelta(delta.content());
                            }
                        }
                        streamingCardManager.updateContent(sessionKey, progress.snapshot(), forceFlush);
                    })
                    .doOnError(err -> {
                        log.error("[feishu-stream] stream error: sessionKey={}, err={}",
                                sessionKey, err.getMessage());
                    })
                    .blockLast(Duration.ofMinutes(5));

            String finalContent = accumulator.toString();
            // Card streaming never touches renderAndSend, so apply the same
            // outbound filters before the final card snapshot is assembled.
            String cardContent = filterOutboundContent(finalContent);
            if (cardContent.isBlank()) {
                cardContent = "";
            }
            if (progressEnabled) {
                String heldNarration = narrationTracker.settle(!cardContent.isBlank());
                if (heldNarration != null && !sameOutboundText(heldNarration, cardContent)) {
                    progress.commitNarration(heldNarration);
                }
                progress.clearPendingNarration();
                cardContent = progress.completedSnapshot(cardContent);
            } else if (cardContent.isBlank()) {
                cardContent = "（无回复内容）";
            }
            // Strip any /api/v1/files/generated/{id} URLs out of the card
            // text (replacing each with a "📎 filename" marker) AND send
            // each cache-resolved file as a native Feishu attachment. The
            // streaming card can only render markdown — without this hop
            // the user sees a broken-looking download link instead of the
            // actual file. Cache-miss URLs fall back to the user-facing
            // retry hint that GeneratedFileScrubber emits.
            String renderedContent = scrubAndSendAttachments(receiveId, cardContent);
            FeishuStreamingCardManager.FinishResult finishResult =
                    streamingCardManager.finishCard(sessionKey, renderedContent);
            if (!finishResult.success()) {
                // The card was delivered but either its terminal content or
                // streaming-mode close was rejected. A regular message is the
                // only reliable fallback after both CardKit attempts fail.
                log.warn("[feishu-stream] Card finalization incomplete (contentUpdated={}, closed={}); "
                                + "falling back to regular message: sessionKey={}",
                        finishResult.finalContentUpdated(), finishResult.streamingClosed(), sessionKey);
                sendMessage(receiveId, renderedContent);
            }
            if (!finishResult.streamingClosed()) {
                log.warn("[feishu-stream] Card streaming mode could not be closed after retry: sessionKey={}",
                        sessionKey);
            }
            log.info("[feishu-stream] Card streaming completed: sessionKey={}, contentLen={}",
                    sessionKey, renderedContent.length());
            // Execution-trace text is channel presentation only. Never return
            // it to the router as assistant content or it will pollute the
            // next turn's LLM history. Preserve the legacy empty placeholder
            // only when progress rendering was explicitly disabled.
            return progressEnabled
                    ? finalContent
                    : (finalContent.isBlank() ? cardContent : finalContent);

        } catch (Exception e) {
            log.error("[feishu-stream] Card streaming failed: sessionKey={}, err={}",
                    sessionKey, e.getMessage(), e);

            // Tag returned content with the "[错误] " prefix so
            // ChannelMessageRouter.isErrorReply flips status='error' on the
            // persisted row and BaseAgent.sanitizeForLlm filters it out of
            // the next turn's history. Without this, partial streaming
            // output (e.g. LLM 400'd mid-stream) would re-enter the prompt
            // as a valid assistant turn and re-trigger the same 400.
            String partial = accumulator.toString();
            String errorPrefix = "[错误] Feishu CardKit streaming failed: " + e.getMessage();
            FeishuStreamingCardManager.FinishResult failureResult =
                    streamingCardManager.failCard(sessionKey, e.getMessage());
            if (!failureResult.success()) {
                String fallbackError = partial.isBlank()
                        ? "⚠️ 处理失败：" + e.getMessage()
                        : partial + "\n\n⚠️ 处理失败：" + e.getMessage();
                log.warn("[feishu-stream] Error card finalization incomplete; sending regular fallback: "
                                + "sessionKey={}, contentUpdated={}, closed={}",
                        sessionKey, failureResult.finalContentUpdated(), failureResult.streamingClosed());
                sendMessage(receiveId, fallbackError);
            }
            if (!partial.isBlank()) {
                return errorPrefix + "\n\n（已生成的部分内容，已忽略）\n" + partial;
            }
            throw new RuntimeException(errorPrefix, e);
        }
    }

    /** Compare text after the same outbound filters the receiver sees. */
    private boolean sameOutboundText(String a, String b) {
        if (a == null || b == null) return false;
        String left = filterOutboundContent(a).trim();
        String right = filterOutboundContent(b).trim();
        return !left.isEmpty() && left.equals(right);
    }

    /**
     * Streaming fallback — accumulate all deltas, then send through the
     * existing {@link #sendMessage} path so the message goes out as a
     * regular text bubble (auto-upgraded to a non-streaming card by the
     * existing {@code card_format} logic when content looks card-worthy).
     */
    private String processStreamAsText(Flux<StreamDelta> stream, ChannelMessage message) {
        StringBuilder accumulator = new StringBuilder();
        stream.doOnNext(delta -> {
                    if (StreamingChannelAdapter.contributesToFinalContent(delta)) {
                        accumulator.append(delta.content());
                    }
                })
                .blockLast(Duration.ofMinutes(5));
        String finalContent = accumulator.toString();
        // sendMessage is called directly (rather than renderAndSend) because
        // Feishu does its own card/text split and chunking, so the channel's
        // message-filter config is applied explicitly here.
        String outbound = filterOutboundContent(finalContent);
        if (!outbound.isBlank()) {
            String replyTarget = message.getReplyToken() != null
                    ? message.getReplyToken()
                    : (message.getChatId() != null ? message.getChatId() : message.getSenderId());
            if (replyTarget != null) {
                // Same scrub-and-upload hop as the streaming card finish path —
                // a generated-file URL in plain text would otherwise reach the
                // user as a markdown link that opens to nothing useful in IM.
                String renderedContent = scrubAndSendAttachments(replyTarget, outbound);
                sendMessageWithQuote(replyTarget, renderedContent, quoteTargetFor(message));
            }
        }
        return finalContent;
    }

    /**
     * Run {@link GeneratedFileScrubber} over outbound text. For every
     * {@code /api/v1/files/generated/{id}} URL the cache resolves, send
     * the bytes as a native Feishu attachment to {@code targetId} via
     * the existing upload path. Returns the rewritten text (URLs replaced
     * with {@code "📎 filename"} markers for hits, retry hints for
     * cache-misses) so the caller can use it for the text bubble / card.
     *
     * <p>No-op when scrubber / uploader / channel entity is missing —
     * returns input unchanged so legacy callers (3-arg ctor, tests)
     * continue to behave like the pre-scrubber adapter. The cost of the
     * regex scan on a normal reply with no generated URLs is one
     * Matcher.find() that returns false, negligible.
     */
    // Package-private so tests can call directly without driving the full
    // streaming pipeline. Production callers are processStream and
    // processStreamAsText, both internal.
    String scrubAndSendAttachments(String targetId, String content) {
        if (content == null || content.isEmpty()
                || generatedFileScrubber == null
                || mediaUploader == null
                || channelEntity == null
                || channelEntity.getId() == null) {
            return content;
        }
        GeneratedFileScrubber.ScrubResult scrubbed = generatedFileScrubber.scrub(content);
        Long channelId = channelEntity.getId();
        for (GeneratedFileScrubber.AttachmentHit hit : scrubbed.attachments()) {
            uploadAndSendAttachment(targetId, channelId,
                    new MediaSource.Bytes(hit.bytes()),
                    hit.fileName(),
                    hit.mediaType(),
                    hit.mimeType(),
                    null);
        }
        return scrubbed.rewrittenText();
    }

    /** Resolve the best id to receive a streaming card — prefer reply token, then chat, then sender. */
    private static String pickReceiveId(ChannelMessage message) {
        if (message == null) return null;
        if (message.getReplyToken() != null && !message.getReplyToken().isBlank()) {
            return message.getReplyToken();
        }
        if (message.getChatId() != null && !message.getChatId().isBlank()) {
            return message.getChatId();
        }
        if (message.getSenderId() != null && !message.getSenderId().isBlank()) {
            return message.getSenderId();
        }
        return null;
    }

    private static String quoteTargetFor(ChannelMessage message) {
        if (message == null) return null;
        if (message.getReplyToMessageId() != null && !message.getReplyToMessageId().isBlank()) {
            return message.getReplyToMessageId();
        }
        return message.getMessageId();
    }

    private boolean isCardStreamingEnabled() {
        // Default true — streaming cards are the better UX when CardKit is
        // available. Operators can flip card_streaming_enabled=false in
        // configJson to fall back to the text path (useful for debugging
        // or when targeting an old Feishu tenant that hasn't rolled out
        // CardKit v1 universally).
        return getConfigBoolean("card_streaming_enabled", true);
    }

    @Override
    public void sendMessage(String targetId, String content) {
        if (httpClient == null) {
            log.warn("[feishu] Channel not started, cannot send message");
            return;
        }
        if (content == null) {
            return;
        }

        ensureTokenValid();

        String cardFormat = getConfigString("card_format", "auto");

        if ("never".equals(cardFormat)) {
            splitTextForFeishu(content, MAX_TEXT_MESSAGE_CHARS)
                    .forEach(c -> sendOneTextChunk(targetId, c));
            return;
        }

        FeishuCardFormatter.ContentFormat fmt = FeishuCardFormatter.detect(content);

        boolean preferCard = "always".equals(cardFormat) || fmt != FeishuCardFormatter.ContentFormat.PLAIN_TEXT;
        if (preferCard) {
            String cardHeader = getConfigString("card_header", FeishuCardFormatter.DEFAULT_MARKDOWN_HEADER);
            boolean sent = sendCard(targetId, FeishuCardFormatter.render(content, fmt, cardHeader));
            if (sent) return;
            // Card path bailed (oversized payload, null guard, or network error) —
            // fall through to text so the user doesn't get nothing.
        }
        splitTextForFeishu(content, MAX_TEXT_MESSAGE_CHARS)
                .forEach(c -> sendOneTextChunk(targetId, c));
    }

    @Override
    public boolean supportsNativeReply() {
        return true;
    }

    /**
     * 带引用上下文发送：飞书用 reply API 把消息挂到入站消息上，
     * 这样每条外发消息都能看到「回复的是哪条」。
     */
    @Override
    public void renderAndSend(String targetId, String content, SendContext ctx) {
        String quoteTarget = quoteTargetOf(ctx);
        if (quoteTarget == null) {
            renderAndSend(targetId, content);
            return;
        }
        sendMessageWithQuote(targetId, filterOutboundContent(content), quoteTarget);
    }

    @Override
    public void sendMessage(String targetId, String content, SendContext ctx) {
        String quoteTarget = quoteTargetOf(ctx);
        if (quoteTarget == null) {
            sendMessage(targetId, content);
            return;
        }
        sendMessageWithQuote(targetId, content, quoteTarget);
    }

    private static String quoteTargetOf(SendContext ctx) {
        ReplyReference ref = ctx == null ? null : ctx.replyReference();
        if (ref == null || ref.messageId() == null || ref.messageId().isBlank()) {
            return null;
        }
        return ref.messageId();
    }

    private void sendMessageWithQuote(String targetId, String content, String quoteTarget) {
        if (quoteTarget == null || quoteTarget.isBlank()) {
            sendMessage(targetId, content);
            return;
        }
        if (httpClient == null) return;
        ensureTokenValid();
        String cardFormat = getConfigString("card_format", "auto");
        if ("never".equals(cardFormat)) {
            sendTextChunksWithQuote(targetId, content, quoteTarget);
            return;
        }
        FeishuCardFormatter.ContentFormat fmt = FeishuCardFormatter.detect(content);
        boolean preferCard = "always".equals(cardFormat) || fmt != FeishuCardFormatter.ContentFormat.PLAIN_TEXT;
        if (preferCard) {
            String cardHeader = getConfigString("card_header", FeishuCardFormatter.DEFAULT_MARKDOWN_HEADER);
            Map<String, Object> card = FeishuCardFormatter.render(content, fmt, cardHeader);
            if (sendCardWithQuote(card, quoteTarget)) return;
        }
        sendTextChunksWithQuote(targetId, content, quoteTarget);
    }

    private void sendTextChunksWithQuote(String targetId, String content, String quoteTarget) {
        List<String> chunks = splitTextForFeishu(content, MAX_TEXT_MESSAGE_CHARS);
        for (int i = 0; i < chunks.size(); i++) {
            String chunk = chunks.get(i);
            if (i == 0) {
                FeishuSendQueue queue = sendQueue;
                if (queue == null) {
                    sendFirstTextChunk(targetId, chunk, quoteTarget);
                } else {
                    queue.submit(targetId, "text", false,
                            () -> sendFirstTextChunk(targetId, chunk, quoteTarget));
                }
            } else {
                sendOneTextChunk(targetId, chunk);
            }
        }
    }

    private void sendFirstTextChunk(String targetId, String content, String quoteTarget) {
        if (!sendTextReplyNow(targetId, content, quoteTarget)) {
            sendTextNow(targetId, content);
        }
    }

    private void sendOneTextChunk(String targetId, String content) {
        FeishuSendQueue queue = sendQueue;
        if (queue == null) {
            sendTextNow(targetId, content);
            return;
        }
        queue.submit(targetId, "text", false, () -> sendTextNow(targetId, content));
    }

    boolean replySucceeded(HttpResponse<String> response) {
        if (response == null || response.statusCode() != 200 || response.body() == null) return false;
        try {
            return objectMapper.readTree(response.body()).path("code").asInt(-1) == 0;
        } catch (Exception e) {
            return false;
        }
    }

    protected boolean sendTextReplyNow(String targetId, String content, String replyToMessageId) {
        ensureTokenValid();
        try {
            String jsonBody = objectMapper.writeValueAsString(Map.of(
                    "msg_type", "text",
                    "content", objectMapper.writeValueAsString(Map.of("text", content)),
                    "reply_in_thread", false
            ));
            HttpResponse<String> response = sendApi("reply_text", token -> HttpRequest.newBuilder()
                    .uri(URI.create(getApiBaseUrl() + "/open-apis/im/v1/messages/"
                            + URLEncoder.encode(replyToMessageId, StandardCharsets.UTF_8) + "/reply"))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody)));
            if (!replySucceeded(response)) {
                log.warn("[feishu] Quoted text reply failed: status={}, body={}",
                        response.statusCode(), response.body());
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("[feishu] Quoted text reply failed; falling back to normal text: {}", e.getMessage());
            return false;
        }
    }

    protected void sendTextNow(String targetId, String content) {
        String apiBase = getApiBaseUrl();
        String receiveIdType = resolveReceiveIdType(targetId);
        try {
            String jsonBody = objectMapper.writeValueAsString(Map.of(
                    "receive_id", targetId,
                    "msg_type", "text",
                    "content", objectMapper.writeValueAsString(Map.of("text", content))
            ));

            HttpResponse<String> response = sendApi("send_text", token -> HttpRequest.newBuilder()
                    .uri(URI.create(apiBase + "/open-apis/im/v1/messages?receive_id_type=" + receiveIdType))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody)));

            if (response.statusCode() != 200) {
                log.warn("[feishu] Send message failed: status={}, body={}", response.statusCode(), response.body());
            } else {
                log.debug("[feishu] Message sent to {}={} ({} chars)", receiveIdType, targetId, content.length());
            }

        } catch (Exception e) {
            log.error("[feishu] Failed to send message: {}", e.getMessage(), e);
        }
    }

    /**
     * Feishu rejects interactive messages whose {@code content} payload exceeds
     * roughly 30 KB once stringified. We compare the serialized card against a
     * slightly tighter ceiling and fall back to plain text rather than letting
     * the request error out at the API.
     */
    static final int MAX_CARD_CONTENT_BYTES = 30_000;

    /**
     * Posts an Interactive Card. Returns {@code true} when the card was sent
     * (HTTP 2xx), {@code false} when a pre-flight check rejected the call
     * (null inputs, channel stopped, payload oversized) or the HTTP request
     * itself failed — letting {@link #sendMessage(String, String)} fall back
     * to plain text instead of going silent.
     *
     * <p>{@code targetId} format follows {@link #resolveReceiveIdType}:
     * {@code "ou_"} prefix → open_id (1:1), anything else → chat_id (group).
     */
    public boolean sendCard(String targetId, Map<String, Object> cardJson) {
        if (httpClient == null) {
            log.warn("[feishu] Channel not started, cannot send card");
            return false;
        }
        if (targetId == null || cardJson == null) {
            log.warn("[feishu] sendCard called with null target or card");
            return false;
        }
        FeishuSendQueue queue = sendQueue;
        if (queue == null) {
            return sendCardNow(targetId, cardJson);
        }
        // 卡片按 critical 入队并等待结果：调用方（审批 / sendMessage 降级）需要
        // 同步知道是否成功，但真正的发送在 worker 里按频控节奏完成。
        java.util.concurrent.CompletableFuture<Boolean> result = new java.util.concurrent.CompletableFuture<>();
        boolean accepted = queue.submit(targetId, "card", true,
                () -> result.complete(sendCardNow(targetId, cardJson)));
        if (!accepted) return false;
        try {
            return result.get(CARD_SEND_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("[feishu] Send card wait failed for {}: {}", targetId, e.getMessage());
            return false;
        }
    }

    private boolean sendCardWithQuote(Map<String, Object> cardJson, String quoteTarget) {
        try {
            String cardContent = objectMapper.writeValueAsString(cardJson);
            if (cardContent.getBytes(StandardCharsets.UTF_8).length > MAX_CARD_CONTENT_BYTES) return false;
            String jsonBody = objectMapper.writeValueAsString(Map.of(
                    "msg_type", "interactive",
                    "content", cardContent,
                    "reply_in_thread", false
            ));
            HttpResponse<String> response = sendApi("reply_card", token -> HttpRequest.newBuilder()
                    .uri(URI.create(getApiBaseUrl() + "/open-apis/im/v1/messages/"
                            + URLEncoder.encode(quoteTarget, StandardCharsets.UTF_8) + "/reply"))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody)));
            if (!replySucceeded(response)) {
                log.warn("[feishu] Quoted card reply failed: status={}, body={}",
                        response.statusCode(), response.body());
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("[feishu] Quoted card reply failed; falling back to normal card: {}", e.getMessage());
            return false;
        }
    }

    private boolean sendCardNow(String targetId, Map<String, Object> cardJson) {
        ensureTokenValid();
        String apiBase = getApiBaseUrl();
        String receiveIdType = resolveReceiveIdType(targetId);
        try {
            String cardContent = objectMapper.writeValueAsString(cardJson);
            int cardBytes = cardContent.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (cardBytes > MAX_CARD_CONTENT_BYTES) {
                log.warn("[feishu] Card content {} bytes exceeds {} byte limit, falling back to text",
                        cardBytes, MAX_CARD_CONTENT_BYTES);
                return false;
            }
            String jsonBody = objectMapper.writeValueAsString(Map.of(
                    "receive_id", targetId,
                    "msg_type", "interactive",
                    "content", cardContent
            ));
            HttpResponse<String> response = sendApi("send_card", token -> HttpRequest.newBuilder()
                    .uri(URI.create(apiBase + "/open-apis/im/v1/messages?receive_id_type=" + receiveIdType))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody)));
            if (response.statusCode() != 200) {
                log.warn("[feishu] Send card failed: status={}, body={}", response.statusCode(), response.body());
                return false;
            }
            log.debug("[feishu] Card sent to {} (type={})", targetId, receiveIdType);
            return true;
        } catch (Exception e) {
            log.error("[feishu] Failed to send card: {}", e.getMessage(), e);
            return false;
        }
    }

    public void updateCard(String messageId, Map<String, Object> cardJson) {
        if (httpClient == null) {
            log.warn("[feishu] Channel not started, cannot update card");
            return;
        }
        if (messageId == null || cardJson == null) {
            log.warn("[feishu] updateCard called with null messageId or card");
            return;
        }
        FeishuSendQueue queue = sendQueue;
        if (queue == null) {
            updateCardNow(messageId, cardJson);
            return;
        }
        queue.submit(messageId, "card_update", false, () -> updateCardNow(messageId, cardJson));
    }

    private void updateCardNow(String messageId, Map<String, Object> cardJson) {
        ensureTokenValid();
        String apiBase = getApiBaseUrl();
        try {
            String jsonBody = objectMapper.writeValueAsString(Map.of(
                    "msg_type", "interactive",
                    "content", objectMapper.writeValueAsString(cardJson)
            ));
            HttpResponse<String> response = sendApi("update_card", token -> HttpRequest.newBuilder()
                    .uri(URI.create(apiBase + "/open-apis/im/v1/messages/" + messageId))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Authorization", "Bearer " + token)
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(jsonBody)));
            if (response.statusCode() != 200) {
                log.warn("[feishu] Update card failed: status={}, body={}", response.statusCode(), response.body());
            } else {
                log.debug("[feishu] Card updated: messageId={}", messageId);
            }
        } catch (Exception e) {
            log.error("[feishu] Failed to update card: {}", e.getMessage(), e);
        }
    }

    /**
     * Split a possibly-oversized message into chunks no larger than
     * {@code maxChars}, preferring paragraph (\n\n) then line (\n) then
     * whitespace boundaries. Hard-cuts as a last resort so we never silently
     * drop content.
     */
    static List<String> splitTextForFeishu(String content, int maxChars) {
        if (content == null || content.isEmpty()) {
            return List.of();
        }
        if (content.length() <= maxChars) {
            return List.of(content);
        }
        List<String> chunks = new ArrayList<>();
        int idx = 0;
        int n = content.length();
        while (idx < n) {
            int end = Math.min(idx + maxChars, n);
            if (end < n) {
                int boundary = -1;
                int paragraphCut = content.lastIndexOf("\n\n", end);
                if (paragraphCut > idx + maxChars / 2) {
                    boundary = paragraphCut + 2;
                }
                if (boundary < 0) {
                    int lineCut = content.lastIndexOf('\n', end);
                    if (lineCut > idx + maxChars / 2) {
                        boundary = lineCut + 1;
                    }
                }
                if (boundary < 0) {
                    int spaceCut = content.lastIndexOf(' ', end);
                    if (spaceCut > idx + maxChars / 2) {
                        boundary = spaceCut + 1;
                    }
                }
                if (boundary > idx) {
                    end = boundary;
                }
            }
            chunks.add(content.substring(idx, end));
            idx = end;
        }
        return chunks;
    }

    @Override
    public void sendContentParts(String targetId, List<MessageContentPart> parts) {
        if (httpClient == null) {
            log.warn("[feishu] Channel not started, cannot send message");
            return;
        }
        if (parts == null || parts.isEmpty()) return;

        ensureTokenValid();

        // Carry an explicit channelId for media uploads. Available on
        // the entity since CRUD; only null in degenerate test stubs.
        Long channelId = channelEntity != null ? channelEntity.getId() : null;

        for (MessageContentPart part : parts) {
            if (part == null) continue;
            try {
                switch (part.getType()) {
                    case "text" -> handleTextPart(targetId, channelId, part);
                    case "refusal" -> {
                        String refusal = part.getText();
                        if (refusal != null && !refusal.isBlank()) {
                            sendMessage(targetId, "⚠️ " + refusal);
                        }
                    }
                    case "image" -> handleMediaPart(targetId, channelId, part, "image", "image.jpg");
                    case "file" -> handleMediaPart(targetId, channelId, part, "file", "file.bin");
                    case "audio" -> handleMediaPart(targetId, channelId, part, "audio", "voice_reply.opus");
                    case "video" -> handleMediaPart(targetId, channelId, part, "video", "video.mp4");
                    default -> {
                        if (part.getText() != null) sendMessage(targetId, part.getText());
                    }
                }
            } catch (Exception e) {
                log.error("[feishu] Failed to send content part ({}): {}", part.getType(), e.getMessage());
            }
        }
    }

    /**
     * Handle one text part: if the scrubber is wired, rewrite any
     * {@code /api/v1/files/generated/{id}} URL to a {@code "📎 filename"}
     * marker and upload the cached bytes as a native attachment; if not,
     * fall back to sending the text as-is (legacy behavior).
     */
    private void handleTextPart(String targetId, Long channelId, MessageContentPart part) {
        String text = part.getText() != null ? part.getText() : "";
        if (generatedFileScrubber == null || mediaUploader == null || channelId == null) {
            sendMessage(targetId, text);
            return;
        }
        GeneratedFileScrubber.ScrubResult scrubbed = generatedFileScrubber.scrub(text);
        sendMessage(targetId, scrubbed.rewrittenText());
        for (GeneratedFileScrubber.AttachmentHit hit : scrubbed.attachments()) {
            uploadAndSendAttachment(targetId, channelId,
                    new MediaSource.Bytes(hit.bytes()),
                    hit.fileName(),
                    hit.mediaType(),
                    hit.mimeType(),
                    null);
        }
    }

    /**
     * Handle one image / file / audio / video part. If {@code mediaId} is
     * already a Feishu key (image_key / file_key) — e.g. echoed back
     * from an earlier inbound message — send directly. Otherwise build a
     * {@link MediaSource} from {@code path} / {@code fileUrl} /
     * {@code text}(base64 not yet supported here) and upload via the SDK
     * uploader first.
     */
    private void handleMediaPart(String targetId, Long channelId, MessageContentPart part,
                                 String mediaType, String defaultFileName) {
        // 1. mediaId is already a Feishu key → send straight away
        String existingKey = part.getMediaId();
        if (existingKey != null && (existingKey.startsWith("img_") || existingKey.startsWith("file_"))) {
            String keyField = "image".equals(mediaType) ? "image_key" : "file_key";
            sendFeishuMedia(targetId, mediaType, Map.of(keyField, existingKey));
            return;
        }
        if (mediaUploader == null || channelId == null) {
            sendFallbackText(targetId, part, mediaType);
            return;
        }
        MediaSource source = resolveSource(part);
        if (source == null) {
            sendFallbackText(targetId, part, mediaType);
            return;
        }
        String fileName = part.getFileName() != null ? part.getFileName() : defaultFileName;
        uploadAndSendAttachment(targetId, channelId, source, fileName,
                mediaType, part.getContentType(), null);
    }

    /**
     * Resolve a {@link MessageContentPart}'s payload source — prefer
     * already-on-disk path, fall back to fileUrl. Returns {@code null}
     * when neither is usable (e.g. the part only carries a placeholder).
     */
    private static MediaSource resolveSource(MessageContentPart part) {
        if (part.getPath() != null && !part.getPath().isBlank()) {
            java.nio.file.Path p = java.nio.file.Path.of(part.getPath());
            if (java.nio.file.Files.exists(p)) {
                return new MediaSource.LocalPath(p);
            }
        }
        String url = part.getFileUrl();
        if (url != null && !url.isBlank()) {
            return new MediaSource.RemoteUrl(url);
        }
        return null;
    }

    /**
     * Upload via the SDK-backed uploader and dispatch the resulting
     * key as a Feishu media message. Surfaces any rejection /
     * downgrade note as a follow-up text bubble so users understand
     * why a bubble isn't native.
     */
    // Package-private + non-final so tests can override and capture upload
    // attempts without standing up a real Feishu HTTP client.
    void uploadAndSendAttachment(String targetId, Long channelId,
                                  MediaSource source, String fileName,
                                  String mediaType, String contentType,
                                  Integer durationMillis) {
        try {
            MediaUploadResult result = mediaUploader.upload(new MediaUploadRequest(
                    channelId, source, fileName, mediaType, contentType, durationMillis));
            String finalType = result.finalMediaType();
            String keyField = "image".equals(finalType) ? "image_key" : "file_key";
            sendFeishuMedia(targetId, finalType, Map.of(keyField, result.mediaId()));
            if (result.downgradeNote() != null) {
                sendMessage(targetId, "ℹ️ " + result.downgradeNote());
            }
        } catch (MediaUploadException e) {
            log.warn("[feishu] Upload rejected for {} ({}): {}", fileName, mediaType, e.getMessage());
            sendMessage(targetId, "⚠️ " + e.getMessage());
        } catch (Exception e) {
            log.error("[feishu] Upload failed for {} ({}): {}", fileName, mediaType, e.getMessage(), e);
            sendMessage(targetId, "⚠️ 附件 " + fileName + " 发送失败：" + e.getMessage());
        }
    }

    /**
     * Last-ditch text representation when neither a Feishu key nor a
     * usable source could be derived from the part. Keeps the bubble
     * informative instead of swallowing the message.
     */
    private void sendFallbackText(String targetId, MessageContentPart part, String mediaType) {
        StringBuilder sb = new StringBuilder("⚠️ 无法发送 ");
        sb.append(mediaType);
        if (part.getFileName() != null) sb.append("：").append(part.getFileName());
        if (part.getFileUrl() != null) sb.append(" (").append(part.getFileUrl()).append(")");
        sendMessage(targetId, sb.toString());
    }

    private void sendFeishuMedia(String targetId, String msgType, Map<String, Object> content) {
        FeishuSendQueue queue = sendQueue;
        if (queue == null) {
            sendMediaNow(targetId, msgType, content);
            return;
        }
        queue.submit(targetId, "media", false, () -> sendMediaNow(targetId, msgType, content));
    }

    private void sendMediaNow(String targetId, String msgType, Map<String, Object> content) {
        String apiBase = getApiBaseUrl();
        String receiveIdType = resolveReceiveIdType(targetId);
        try {
            String jsonBody = objectMapper.writeValueAsString(Map.of(
                    "receive_id", targetId,
                    "msg_type", msgType,
                    "content", objectMapper.writeValueAsString(content)
            ));

            HttpResponse<String> response = sendApi("send_media", token -> HttpRequest.newBuilder()
                    .uri(URI.create(apiBase + "/open-apis/im/v1/messages?receive_id_type=" + receiveIdType))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody)));
            if (response.statusCode() != 200) {
                log.warn("[feishu] Send {} failed: status={}, body={}", msgType, response.statusCode(), response.body());
            }
        } catch (Exception e) {
            log.error("[feishu] Failed to send {}: {}", msgType, e.getMessage(), e);
        }
    }

    // ==================== 主动推送 ====================

    @Override
    public boolean supportsProactiveSend() {
        return true;
    }

    /**
     * 主动推送消息
     * <p>
     * targetId 可以是：
     * - chat_id（以 oc_ 开头）：发送到群聊
     * - open_id（以 ou_ 开头）：发送到个人
     * - 其他：默认按 chat_id 处理
     */
    @Override
    public void proactiveSend(String targetId, String content) {
        if (httpClient == null) {
            log.warn("[feishu] Channel not started, cannot proactive send");
            return;
        }
        FeishuSendQueue queue = sendQueue;
        if (queue == null) {
            proactiveSendNow(targetId, content);
            return;
        }
        queue.submit(targetId, "proactive", false, () -> proactiveSendNow(targetId, content));
    }

    private void proactiveSendNow(String targetId, String content) {
        ensureTokenValid();
        String apiBase = getApiBaseUrl();
        String receiveIdType = resolveReceiveIdType(targetId);

        try {
            String jsonBody = objectMapper.writeValueAsString(Map.of(
                    "receive_id", targetId,
                    "msg_type", "text",
                    "content", objectMapper.writeValueAsString(Map.of("text", content))
            ));

            HttpResponse<String> response = sendApi("proactive_send", token -> HttpRequest.newBuilder()
                    .uri(URI.create(apiBase + "/open-apis/im/v1/messages?receive_id_type=" + receiveIdType))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody)));
            if (response.statusCode() != 200) {
                log.warn("[feishu] Proactive send failed: status={}, body={}", response.statusCode(), response.body());
            } else {
                log.debug("[feishu] Proactive message sent to {} (type={})", targetId, receiveIdType);
            }
        } catch (Exception e) {
            log.error("[feishu] Failed to proactive send: {}", e.getMessage(), e);
        }
    }

    @Override
    public String getChannelType() {
        return CHANNEL_TYPE;
    }

    /**
     * WebSocket mode opens a long-lived connection to Lark's gateway, which
     * caps concurrent connections per bot app (~2). In a multi-instance
     * deployment every node would race for that quota and reconnect-loop on
     * {@code 1000040350: the number of connections exceeded the limit}.
     * The leader gate ensures only one node holds the connection at a time.
     *
     * <p>Webhook mode is exempt: callbacks are HTTP-fanned by the load
     * balancer, so all nodes can safely subscribe.
     */
    @Override
    public boolean requiresSingleLeader() {
        return "websocket".equals(getConfigString("connection_mode", "websocket"));
    }
}
