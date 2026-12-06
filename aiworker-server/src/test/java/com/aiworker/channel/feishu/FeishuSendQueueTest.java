package com.aiworker.channel.feishu;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 发送队列语义：同目标串行、非关键任务满则丢、关键任务不丢、关闭能排水。
 */
class FeishuSendQueueTest {

    @Test
    @DisplayName("same target keeps submission order with 2 workers")
    void sameTargetIsSerialized() throws Exception {
        FeishuSendQueue queue = new FeishuSendQueue(1L, 100_000, 2, 100);
        try {
            List<Integer> order = Collections.synchronizedList(new ArrayList<>());
            AtomicInteger active = new AtomicInteger();
            AtomicInteger maxActive = new AtomicInteger();
            int total = 30;
            CountDownLatch done = new CountDownLatch(total);
            for (int i = 0; i < total; i++) {
                int seq = i;
                assertTrue(queue.submit("target-a", "text", false, () -> {
                    int now = active.incrementAndGet();
                    maxActive.accumulateAndGet(now, Math::max);
                    order.add(seq);
                    Thread.sleep(2);
                    active.decrementAndGet();
                    done.countDown();
                }));
            }
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertEquals(1, maxActive.get(), "same target must not run concurrently");
            assertEquals(total, order.size());
            for (int i = 0; i < total; i++) {
                assertEquals(i, order.get(i));
            }
        } finally {
            queue.close();
        }
    }

    @Test
    @DisplayName("non-critical task is dropped when the lane is full")
    void dropsNonCriticalWhenFull() throws Exception {
        FeishuSendQueue queue = new FeishuSendQueue(2L, 100_000, 1, 1);
        try {
            CountDownLatch workerBusy = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            // 占住唯一 worker
            assertTrue(queue.submit("t", "text", false, () -> {
                workerBusy.countDown();
                release.await();
            }));
            assertTrue(workerBusy.await(5, TimeUnit.SECONDS));
            // lane 容量 1：第一条占满 lane，第二条必丢
            assertTrue(queue.submit("t", "text", false, () -> {}));
            assertFalse(queue.submit("t", "text", false, () -> {}));
            assertEquals(1, queue.droppedCount());
            release.countDown();
        } finally {
            queue.close();
        }
    }

    @Test
    @DisplayName("critical task is never dropped when the lane is full")
    void criticalTaskWaitsForSpace() throws Exception {
        FeishuSendQueue queue = new FeishuSendQueue(3L, 100_000, 1, 1);
        try {
            CountDownLatch workerBusy = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            assertTrue(queue.submit("t", "text", false, () -> {
                workerBusy.countDown();
                release.await();
            }));
            assertTrue(workerBusy.await(5, TimeUnit.SECONDS));
            assertTrue(queue.submit("t", "text", false, () -> {})); // 占满 lane

            CountDownLatch criticalRan = new CountDownLatch(1);
            Thread submitter = new Thread(() ->
                    queue.submit("t", "card", true, criticalRan::countDown));
            submitter.start();
            Thread.sleep(200);          // 让 critical 在 offer 上等待
            release.countDown();        // 释放 worker，lane 腾位

            assertTrue(criticalRan.await(10, TimeUnit.SECONDS), "critical task must eventually run");
            submitter.join(5_000);
            assertEquals(0, queue.droppedCount());
        } finally {
            queue.close();
        }
    }

    @Test
    @DisplayName("close drains queued tasks")
    void closeDrainsQueuedTasks() throws Exception {
        FeishuSendQueue queue = new FeishuSendQueue(4L, 100_000, 1, 100);
        AtomicInteger ran = new AtomicInteger();
        for (int i = 0; i < 10; i++) {
            assertTrue(queue.submit("t", "text", false, ran::incrementAndGet));
        }
        queue.close();
        // close 等待 worker 排水（≤2s），10 个空任务应全部执行
        assertEquals(10, ran.get());
    }
}