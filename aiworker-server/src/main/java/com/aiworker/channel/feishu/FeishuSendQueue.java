package com.aiworker.channel.feishu;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tags;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/**
 * 每渠道有界发送队列：把飞书出站调用从 WS 回调 / SSE 线程里摘出来，
 * 由固定 worker 按令牌桶速率执行。
 *
 * <h2>排序</h2>
 * 按 {@code key}（消息目标 id）哈希路由到固定 lane，同一目标的文本分片、
 * 卡片更新严格串行；不同目标可并行，保留 2–4 个 worker 的吞吐。
 *
 * <h2>丢弃策略</h2>
 * 普通消息在 lane 满时直接丢弃并计数告警（防止慢链路把内存拖爆）；
 * {@code critical}（审批卡等）在满时最多等待 30s，仍满则降级为调用线程内联执行 ——
 * 宁可让单个调用方慢一点，也不能丢审批。
 */
@Slf4j
final class FeishuSendQueue implements AutoCloseable {

    @FunctionalInterface
    interface SendTask {
        void run() throws Exception;
    }

    private record Queued(String type, SendTask task) {}

    private static final int MAX_WORKERS = 4;
    private static final long CRITICAL_WAIT_MS = 30_000L;

    private final long channelId;
    private final FeishuRateLimiter rateLimiter;
    private final List<ArrayBlockingQueue<Queued>> lanes = new ArrayList<>();
    private final List<Thread> workers = new ArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final LongAdder dropped = new LongAdder();

    FeishuSendQueue(long channelId, long qps, int workerCount, int capacityPerWorker) {
        this.channelId = channelId;
        int effectiveWorkers = Math.max(1, Math.min(MAX_WORKERS, workerCount));
        int capacity = Math.max(1, capacityPerWorker);
        this.rateLimiter = new FeishuRateLimiter(channelId, qps);
        for (int i = 0; i < effectiveWorkers; i++) {
            ArrayBlockingQueue<Queued> lane = new ArrayBlockingQueue<>(capacity);
            lanes.add(lane);
            Thread t = new Thread(() -> runLane(lane), "feishu-send-" + channelId + "-" + i);
            t.setDaemon(true);
            workers.add(t);
            t.start();
        }
        Metrics.globalRegistry.gauge("feishu.send.queue_depth",
                Tags.of("channel", String.valueOf(channelId)), this, FeishuSendQueue::depth);
        log.info("[feishu] Send queue started: channel={}, workers={}, capacity/lane={}, qps={}",
                channelId, effectiveWorkers, capacity, qps);
    }

    /**
     * @return true when the task was accepted; false when a non-critical task
     *         was dropped because the lane is full (or the queue is closed).
     */
    boolean submit(String key, String type, boolean critical, SendTask task) {
        if (closed.get()) return false;
        ArrayBlockingQueue<Queued> lane = lanes.get(Math.floorMod(key.hashCode(), lanes.size()));
        Queued queued = new Queued(type, task);
        if (lane.offer(queued)) return true;
        if (!critical) {
            dropped.increment();
            Metrics.globalRegistry
                    .counter("feishu.send.dropped", "channel", String.valueOf(channelId), "type", type)
                    .increment();
            log.warn("[feishu] Send queue full (channel={}, type={}); dropping message", channelId, type);
            return false;
        }
        try {
            if (lane.offer(queued, CRITICAL_WAIT_MS, TimeUnit.MILLISECONDS)) return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log.warn("[feishu] Critical send queue full (channel={}, type={}); running inline", channelId, type);
        runInline(queued);
        return true;
    }

    int depth() {
        int total = 0;
        for (ArrayBlockingQueue<Queued> lane : lanes) total += lane.size();
        return total;
    }

    long droppedCount() {
        return dropped.sum();
    }

    private void runLane(ArrayBlockingQueue<Queued> lane) {
        while (!closed.get() || !lane.isEmpty()) {
            Queued queued;
            try {
                queued = lane.poll(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (queued == null) continue;
            try {
                rateLimiter.acquire();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            runInline(queued);
        }
    }

    private void runInline(Queued queued) {
        long startedAt = System.nanoTime();
        try {
            queued.task().run();
            Metrics.globalRegistry
                    .timer("feishu.send.duration", "type", queued.type(),
                            "channel", String.valueOf(channelId), "outcome", "ok")
                    .record(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS);
        } catch (Exception e) {
            Metrics.globalRegistry
                    .timer("feishu.send.duration", "type", queued.type(),
                            "channel", String.valueOf(channelId), "outcome", "error")
                    .record(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS);
            log.warn("[feishu] Send task failed (channel={}, type={}): {}",
                    channelId, queued.type(), e.getMessage());
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        // Graceful: workers drain their lanes then exit on the closed flag.
        for (Thread worker : workers) {
            try {
                worker.join(2_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (worker.isAlive()) worker.interrupt();
        }
        log.info("[feishu] Send queue stopped: channel={}, dropped={}", channelId, dropped.sum());
    }
}