package com.aiworker.common.observability;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TraceContextTest {

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    @Test
    @DisplayName("generate produces a valid, unique 16-char id")
    void generatesValidIds() {
        String a = TraceContext.generate();
        String b = TraceContext.generate();

        assertEquals(16, a.length());
        assertTrue(TraceContext.isValid(a));
        assertNotEquals(a, b);
    }

    @Test
    @DisplayName("isValid rejects blank, short and whitespace-containing values")
    void validatesInboundIds() {
        assertTrue(TraceContext.isValid("abc12345"));
        assertTrue(TraceContext.isValid("abc.def_123-XYZ"));
        assertFalse(TraceContext.isValid(null));
        assertFalse(TraceContext.isValid("short"));
        assertFalse(TraceContext.isValid("bad value with spaces"));
        assertFalse(TraceContext.isValid("x".repeat(65)));
    }

    @Test
    @DisplayName("currentOrCreate reuses an existing id")
    void reusesExisting() {
        TraceContext.set("existing-id-1");
        assertEquals("existing-id-1", TraceContext.currentOrCreate());
    }

    @Test
    @DisplayName("wrap carries the captured id to another thread and restores afterwards")
    void wrapCarriesAndRestores() throws Exception {
        TraceContext.set("origin-trace");
        AtomicReference<String> seen = new AtomicReference<>();

        Thread worker = new Thread(TraceContext.wrap(() -> seen.set(TraceContext.current())));
        worker.start();
        worker.join();

        assertEquals("origin-trace", seen.get());
        assertEquals("origin-trace", TraceContext.current(), "restores the caller's id");
    }

    @Test
    @DisplayName("wrap supplier propagates and restores")
    void wrapSupplier() {
        TraceContext.set("supplier-trace");
        String value = TraceContext.wrap(TraceContext::current).get();
        assertEquals("supplier-trace", value);
        assertEquals("supplier-trace", TraceContext.current());
    }

    @Test
    @DisplayName("wrap on a thread without a trace generates one for the task only")
    void wrapWithoutCurrentGenerates() throws Exception {
        TraceContext.clear();
        AtomicReference<String> seen = new AtomicReference<>();

        Thread worker = new Thread(TraceContext.wrap(() -> seen.set(TraceContext.current())));
        worker.start();
        worker.join();

        assertTrue(TraceContext.isValid(seen.get()));
        assertNull(TraceContext.current(), "caller thread stays untouched");
    }
}