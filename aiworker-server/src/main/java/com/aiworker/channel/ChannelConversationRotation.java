package com.aiworker.channel;

import com.aiworker.channel.model.ChannelConversationStateEntity;
import com.aiworker.channel.repository.ChannelConversationStateMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 渠道会话轮转：让 /new 真正开启新会话，并支持“空闲超时自动新会话”。
 * <p>
 * 渠道会话 id 的格式固定为 {@code {channelType}:{channelId}:{chatId|senderId}}，
 * 过去无法变更——/new 只能原地清空。这里引入“代际”（generation）：
 * 基础 id 保持不变，代际 0 直接用基础 id，代际 N（≥1）追加 {@code ~N}。
 * 每代是一条独立的 aiworker_conversation 行，因此旧对话在 Web 端仍可查看，
 * 长期记忆（PROFILE.md / MEMORY.md）不随会话切换丢失。
 * <p>
 * 代际与最后活跃时间持久化在 aiworker_channel_conversation_state，内存缓存热路径。
 * 只有正常入站消息会刷新活跃时间；控制命令（/new 等）不会触发空闲轮转。
 *
 * @author aiworker Team
 */
@Slf4j
@Component
public class ChannelConversationRotation {

    /** 代际后缀分隔符；{@code ~} 在 URL 中合法，落盘时会被 sanitize 成 {@code _}，不会与基础目录冲突。 */
    static final String GENERATION_SEPARATOR = "~";

    /** 活跃时间落库节流：60 秒内的连续消息只更新内存。 */
    private static final long ACTIVITY_PERSIST_INTERVAL_MS = 60_000L;

    private final ChannelConversationStateMapper stateMapper;

    /** 空闲多少小时后下一条消息自动开新会话；<=0 关闭自动轮转。 */
    private final long idleHours;

    private final LongSupplier clock;

    private final ConcurrentHashMap<String, State> cache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();

    @Autowired
    public ChannelConversationRotation(
            ChannelConversationStateMapper stateMapper,
            @Value("${aiworker.channel.auto-new-session-idle-hours:12}") long idleHours) {
        this(stateMapper, idleHours, System::currentTimeMillis);
    }

    ChannelConversationRotation(ChannelConversationStateMapper stateMapper, long idleHours,
                                LongSupplier clock) {
        this.stateMapper = stateMapper;
        this.idleHours = idleHours;
        this.clock = clock;
    }

    /** 当前活跃会话 id（只读，不刷新活跃时间）。 */
    public String active(String conversationIdOrBase) {
        String base = baseOf(conversationIdOrBase);
        if (base == null) return null;
        return idFor(base, state(base).generation());
    }

    /**
     * 预计下一条入站消息会落到哪个会话 id：已超过空闲阈值则为下一代的 id。
     * 只读、不落库——供适配器在消息真正入队前确定附件目录。
     */
    public String preview(String conversationIdOrBase) {
        String base = baseOf(conversationIdOrBase);
        if (base == null) return null;
        State current = state(base);
        int generation = isIdleExpired(current) ? current.generation() + 1 : current.generation();
        return idFor(base, generation);
    }

    /**
     * 处理一条正常入站消息：超过空闲阈值则切到下一代并落库，同时刷新活跃时间。
     * 幂等——同一批防抖消息重复调用返回同一个 id。
     */
    public String onInbound(String conversationIdOrBase) {
        String base = baseOf(conversationIdOrBase);
        if (base == null) return null;
        synchronized (lockFor(base)) {
            State current = state(base);
            long now = clock.getAsLong();
            boolean expired = isIdleExpired(current);
            int generation = expired ? current.generation() + 1 : current.generation();
            boolean persist = expired
                    || now - current.lastPersistMillis() >= ACTIVITY_PERSIST_INTERVAL_MS;
            cache.put(base, new State(generation, now,
                    persist ? now : current.lastPersistMillis()));
            if (persist) {
                persistState(base, generation, now);
            }
            if (expired) {
                log.info("[channel] Idle {}h exceeded for {}; starting new session {} (previous conversation kept)",
                        idleHours, base, idFor(base, generation));
            }
            return idFor(base, generation);
        }
    }

    /** 强制开启新会话（/new），返回新会话 id。 */
    public String rotate(String conversationIdOrBase) {
        String base = baseOf(conversationIdOrBase);
        if (base == null) return null;
        synchronized (lockFor(base)) {
            State current = state(base);
            int generation = current.generation() + 1;
            long now = clock.getAsLong();
            cache.put(base, new State(generation, now, now));
            persistState(base, generation, now);
            log.info("[channel] New session requested for {}; rotated to {}", base, idFor(base, generation));
            return idFor(base, generation);
        }
    }

    // ==================== 内部实现 ====================

    private record State(int generation, long lastActivityMillis, long lastPersistMillis) {}

    private boolean isIdleExpired(State state) {
        if (idleHours <= 0 || state.lastActivityMillis() <= 0) {
            return false;
        }
        return clock.getAsLong() - state.lastActivityMillis() >= idleHours * 3_600_000L;
    }

    private State state(String base) {
        State cached = cache.get(base);
        if (cached != null) return cached;
        State loaded = loadState(base);
        if (loaded == null) {
            // 读取失败不缓存，避免把旧代际误判成 0 代。
            return new State(0, 0L, 0L);
        }
        State previous = cache.putIfAbsent(base, loaded);
        return previous != null ? previous : loaded;
    }

    private State loadState(String base) {
        try {
            ChannelConversationStateEntity row = stateMapper.selectById(base);
            if (row == null) return new State(0, 0L, 0L);
            int generation = row.getGeneration() == null ? 0 : row.getGeneration();
            long lastActivity = row.getLastActivityTime() == null ? 0L
                    : row.getLastActivityTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            // 已加载的值视为已落库，避免启动后第一条消息重复写。
            return new State(generation, lastActivity, lastActivity);
        } catch (Exception e) {
            log.warn("[channel] Failed to load conversation rotation state for {}: {}", base, e.getMessage());
            return null;
        }
    }

    private void persistState(String base, int generation, long nowMillis) {
        try {
            ChannelConversationStateEntity row = stateMapper.selectById(base);
            boolean insert = row == null;
            if (insert) row = new ChannelConversationStateEntity();
            row.setBaseId(base);
            row.setGeneration(generation);
            row.setLastActivityTime(LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(nowMillis), ZoneId.systemDefault()));
            if (insert) stateMapper.insert(row);
            else stateMapper.updateById(row);
        } catch (Exception e) {
            // 持久化失败不能阻断消息处理：内存中的代际仍然生效，重启后会退回旧代际。
            log.warn("[channel] Failed to persist conversation rotation state for {}: {}", base, e.getMessage());
        }
    }

    private Object lockFor(String base) {
        return locks.computeIfAbsent(base, k -> new Object());
    }

    static String idFor(String base, int generation) {
        return generation <= 0 ? base : base + GENERATION_SEPARATOR + generation;
    }

    /** 代会话 id 的轮换代际；无 {@code ~N} 后缀返回 0。 */
    static int generationOf(String conversationId) {
        String base = baseOf(conversationId);
        if (base == null || base.equals(conversationId)) {
            return 0;
        }
        try {
            return Integer.parseInt(conversationId.substring(base.length() + 1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 去掉 {@code ~N} 代际后缀；无后缀时原样返回。 */
    static String baseOf(String conversationId) {
        if (conversationId == null) return null;
        int idx = conversationId.lastIndexOf(GENERATION_SEPARATOR);
        if (idx <= 0 || idx == conversationId.length() - 1) return conversationId;
        for (int i = idx + 1; i < conversationId.length(); i++) {
            if (!Character.isDigit(conversationId.charAt(i))) return conversationId;
        }
        return conversationId.substring(0, idx);
    }
}