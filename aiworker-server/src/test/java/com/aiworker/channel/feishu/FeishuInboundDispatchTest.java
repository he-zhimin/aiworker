package com.aiworker.channel.feishu;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import com.aiworker.channel.ChannelMessageRouter;
import com.aiworker.channel.model.ChannelEntity;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * P2.6 WS 回调去阻塞：事件投递到工作池后立即返回；池满时回退内联形成背压。
 */
class FeishuInboundDispatchTest {

    private FeishuChannelAdapter adapter = newAdapter();

    private static FeishuChannelAdapter newAdapter() {
        ChannelEntity ch = new ChannelEntity();
        ch.setId(3L);
        ch.setName("feishu-inbound-test");
        ch.setChannelType("feishu");
        ch.setConfigJson("{\"app_id\":\"cli_x\",\"app_secret\":\"sec\"}");
        return new FeishuChannelAdapter(ch, mock(ChannelMessageRouter.class), new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        adapter.shutdownInboundWorkers();
    }

    @Test
    void dispatchReturnsBeforeSlowTaskFinishes() throws Exception {
        adapter.initInboundWorkers(4);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);

        long begin = System.nanoTime();
        adapter.dispatchInbound(() -> {
            started.countDown();
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            finished.countDown();
        });
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);

        assertTrue(elapsedMs < 50, "投递应立即返回，实际 " + elapsedMs + "ms");
        assertTrue(started.await(1, TimeUnit.SECONDS));
        assertTrue(finished.getCount() == 1L, "任务尚未在调用线程内完成");
        assertTrue(finished.await(2, TimeUnit.SECONDS), "工作线程应最终执行完任务");
    }

    @Test
    void saturatedPoolRunsInlineInsteadOfDropping() throws Exception {
        adapter.initInboundWorkers(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch firstStarted = new CountDownLatch(1);
        adapter.dispatchInbound(() -> {
            firstStarted.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(firstStarted.await(1, TimeUnit.SECONDS));

        AtomicBoolean ranInline = new AtomicBoolean(false);
        long begin = System.nanoTime();
        adapter.dispatchInbound(() -> ranInline.set(true));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);

        assertTrue(ranInline.get(), "池满时必须内联执行而不是丢消息");
        assertTrue(elapsedMs >= 150, "应先等待 permit，实际 " + elapsedMs + "ms");
        release.countDown();
    }

    @Test
    void withoutWorkersRunsInline() {
        AtomicBoolean ran = new AtomicBoolean(false);
        adapter.dispatchInbound(() -> ran.set(true));
        assertTrue(ran.get());
    }
}