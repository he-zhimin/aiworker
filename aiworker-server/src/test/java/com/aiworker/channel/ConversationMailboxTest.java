package com.aiworker.channel;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ConversationMailboxTest {

    private static final int CAPACITY = 3;

    @Test
    void quoteIndex_resolvesAndEvictsOldest() {
        ChannelMessageRouter.QuoteIndex index = new ChannelMessageRouter.QuoteIndex(2);
        index.put("m1", "conv-1");
        index.put("m2", "conv-2");
        assertEquals("conv-1", index.get("m1"));
        index.put("m3", "conv-3"); // evicts the least-recently-used (m2: m1 was just read)
        assertEquals("conv-1", index.get("m1"));
        assertEquals("conv-3", index.get("m3"));
        assertNull(index.get("m2"));
        assertNull(index.get("missing"));
    }

    @Test
    void idleMailbox_startsImmediately() {
        ChannelMessageRouter.ConversationMailbox mailbox = new ChannelMessageRouter.ConversationMailbox(CAPACITY);
        assertEquals(ChannelMessageRouter.MAILBOX_START_NOW, mailbox.submit(() -> {}, true));
        assertEquals(1, mailbox.depth());
    }

    @Test
    void busyMailbox_reportsMessagesAhead() {
        ChannelMessageRouter.ConversationMailbox mailbox = new ChannelMessageRouter.ConversationMailbox(CAPACITY);
        assertEquals(0, mailbox.submit(() -> {}, true)); // running
        assertEquals(1, mailbox.submit(() -> {}, true)); // 1 ahead (the running one)
        assertEquals(2, mailbox.submit(() -> {}, true));
        assertEquals(3, mailbox.depth());
    }

    @Test
    void fullMailbox_rejectsWithFullStatus_andDrainsInOrder() {
        ChannelMessageRouter.ConversationMailbox mailbox = new ChannelMessageRouter.ConversationMailbox(CAPACITY);
        mailbox.submit(() -> {}, true); // running
        mailbox.submit(() -> {}, true); // queued 1
        mailbox.submit(() -> {}, true); // queued 2
        mailbox.submit(() -> {}, true); // queued 3 == capacity

        // capacity counts queued tasks only; a 5th submit overflows.
        assertEquals(ChannelMessageRouter.MAILBOX_FULL, mailbox.submit(() -> {}, true));

        assertEquals(CAPACITY + 1, mailbox.depth());
        // The running task is held by its caller; next() only drains the queue.
        for (int i = 0; i < CAPACITY; i++) {
            assertNotNull(mailbox.next());
        }
        assertNull(mailbox.next());
        assertEquals(0, mailbox.depth());
    }

    @Test
    void rejectPolicy_doesNotQueueWhenBusy() {
        ChannelMessageRouter.ConversationMailbox mailbox = new ChannelMessageRouter.ConversationMailbox(CAPACITY);
        assertEquals(0, mailbox.submit(() -> {}, false));
        assertEquals(ChannelMessageRouter.MAILBOX_REJECTED, mailbox.submit(() -> {}, false));
        assertEquals(1, mailbox.depth());
    }

    @Test
    void drainRunsTasksFifoAfterFirst() {
        ChannelMessageRouter.ConversationMailbox mailbox = new ChannelMessageRouter.ConversationMailbox(CAPACITY);
        StringBuilder order = new StringBuilder();
        assertEquals(0, mailbox.submit(() -> order.append('a'), true));
        assertEquals(1, mailbox.submit(() -> order.append('b'), true));
        assertEquals(2, mailbox.submit(() -> order.append('c'), true));

        order.append('a'); // the caller runs the first task itself
        Runnable next;
        while ((next = mailbox.next()) != null) {
            next.run();
        }
        assertEquals("abc", order.toString());
    }

    @Test
    void closeRejectsFurtherSubmissions() {
        ChannelMessageRouter.ConversationMailbox mailbox = new ChannelMessageRouter.ConversationMailbox(CAPACITY);
        mailbox.close();
        assertEquals(ChannelMessageRouter.MAILBOX_REJECTED, mailbox.submit(() -> {}, true));
        assertEquals(0, mailbox.depth());
    }

    @Test
    void concurrentSubmits_startExactlyOneTask() throws Exception {
        ChannelMessageRouter.ConversationMailbox mailbox = new ChannelMessageRouter.ConversationMailbox(10_000);
        AtomicInteger starters = new AtomicInteger();
        int threads = 16;
        Thread[] workers = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            workers[i] = new Thread(() -> {
                if (mailbox.submit(() -> {}, true) == ChannelMessageRouter.MAILBOX_START_NOW) {
                    starters.incrementAndGet();
                }
            });
            workers[i].start();
        }
        for (Thread t : workers) {
            t.join();
        }
        assertEquals(1, starters.get(), "exactly one caller may start the drain");
        assertEquals(threads, mailbox.depth());
    }
}
