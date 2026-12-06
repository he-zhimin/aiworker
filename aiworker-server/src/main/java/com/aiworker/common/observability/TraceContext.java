package com.aiworker.common.observability;

import org.slf4j.MDC;

import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Request-scoped trace id carried in SLF4J MDC.
 * <p>
 * Set by {@link TraceIdFilter} on the servlet thread; async work that leaves
 * that thread must carry it explicitly via {@link #wrap(Supplier)} /
 * {@link #wrap(Runnable)} (or by calling {@link #set(String)} on the worker
 * thread) because MDC is thread-local.
 */
public final class TraceContext {

    public static final String MDC_KEY = "traceId";
    public static final String HEADER = "X-Trace-Id";
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{8,64}");
    private static final int GENERATED_LENGTH = 16;

    private TraceContext() {
    }

    public static String generate() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, GENERATED_LENGTH);
    }

    public static boolean isValid(String traceId) {
        return traceId != null && VALID.matcher(traceId).matches();
    }

    public static String current() {
        return MDC.get(MDC_KEY);
    }

    public static String set(String traceId) {
        MDC.put(MDC_KEY, traceId);
        return traceId;
    }

    public static String currentOrCreate() {
        String existing = current();
        return existing != null && !existing.isBlank() ? existing : set(generate());
    }

    public static void clear() {
        MDC.remove(MDC_KEY);
    }

    /** Runs {@code task} under the trace id that is current when this method is called. */
    public static Runnable wrap(Runnable task) {
        String captured = captureForWrap();
        return () -> {
            String previous = current();
            set(captured);
            try {
                task.run();
            } finally {
                restore(previous);
            }
        };
    }

    /** Same as {@link #wrap(Runnable)} for value-returning work (e.g. CompletableFuture.supplyAsync). */
    public static <T> Supplier<T> wrap(Supplier<T> task) {
        String captured = captureForWrap();
        return () -> {
            String previous = current();
            set(captured);
            try {
                return task.get();
            } finally {
                restore(previous);
            }
        };
    }

    /**
     * Capture for wrapping without mutating the caller's MDC. A blank caller
     * gets a generated id applied only inside the wrapped task.
     */
    private static String captureForWrap() {
        String existing = current();
        return existing != null && !existing.isBlank() ? existing : generate();
    }

    private static void restore(String previous) {
        if (previous == null) {
            clear();
        } else {
            set(previous);
        }
    }
}