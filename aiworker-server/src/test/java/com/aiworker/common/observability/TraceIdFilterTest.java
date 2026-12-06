package com.aiworker.common.observability;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TraceIdFilterTest {

    private final TraceIdFilter filter = new TraceIdFilter();

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    @Test
    @DisplayName("Generates an id, exposes it in the response header and inside the chain")
    void generatesTraceId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/system/health");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> inChain = new AtomicReference<>();
        FilterChain chain = (req, res) -> inChain.set(TraceContext.current());

        filter.doFilter(request, response, chain);

        String header = response.getHeader(TraceContext.HEADER);
        assertNotNull(header);
        assertTrue(TraceContext.isValid(header));
        assertEquals(header, inChain.get());
        assertNull(TraceContext.current(), "MDC is cleared after the request");
    }

    @Test
    @DisplayName("A well-formed inbound header is reused")
    void reusesInboundHeader() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/system/health");
        request.addHeader(TraceContext.HEADER, "client-trace-0001");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> { });

        assertEquals("client-trace-0001", response.getHeader(TraceContext.HEADER));
    }

    @Test
    @DisplayName("A malformed inbound header is replaced instead of trusted")
    void rejectsMalformedHeader() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/system/health");
        request.addHeader(TraceContext.HEADER, "bad header\nwith newline");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> { });

        String header = response.getHeader(TraceContext.HEADER);
        assertNotEquals("bad header\nwith newline", header);
        assertTrue(TraceContext.isValid(header));
    }

    @Test
    @DisplayName("MDC is cleared even when the chain throws")
    void clearsOnException() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/system/health");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {
            throw new IllegalStateException("boom");
        };

        assertThrows(IllegalStateException.class, () -> filter.doFilter(request, response, chain));
        assertNull(TraceContext.current());
    }
}