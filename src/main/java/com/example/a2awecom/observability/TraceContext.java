package com.example.a2awecom.observability;

import java.util.UUID;

import org.slf4j.MDC;

/**
 * One traceId per incoming user message, put in the logging MDC (key "traceId") so every log
 * line of that turn can be grepped together. The log pattern in application.yml prints it.
 */
public final class TraceContext {

    public static final String MDC_KEY = "traceId";

    private TraceContext() {
    }

    public static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    /** Sets the MDC; close the returned scope to restore the previous value. */
    public static Scope begin(String traceId) {
        String prev = MDC.get(MDC_KEY);
        MDC.put(MDC_KEY, traceId);
        return () -> {
            if (prev == null) {
                MDC.remove(MDC_KEY);
            } else {
                MDC.put(MDC_KEY, prev);
            }
        };
    }

    public static String current() {
        return MDC.get(MDC_KEY);
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
