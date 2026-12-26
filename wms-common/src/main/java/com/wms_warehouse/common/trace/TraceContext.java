package com.wms_warehouse.common.trace;

import org.slf4j.MDC;

import java.util.UUID;

/**
 * 全链路 traceId（F-04）。
 *
 * <p>入口由 {@link TraceIdFilter} 从请求头 {@code X-Trace-Id} 取或新生成，写进 MDC；
 * Feign 调用由 {@link TraceFeignInterceptor} 透传；事务消息由 event 体里的 {@code traceId} 透传，
 * 消费端处理时再塞回 MDC。这样一次上架在 gateway / inbound / inventory 三段日志里是同一个 ID。
 */
public final class TraceContext {

    public static final String MDC_KEY = "traceId";

    public static final String HEADER = "X-Trace-Id";

    private TraceContext() {
    }

    public static String get() {
        return MDC.get(MDC_KEY);
    }

    public static String getOrNew() {
        String current = MDC.get(MDC_KEY);
        if (current == null || current.isEmpty()) {
            current = newId();
            MDC.put(MDC_KEY, current);
        }
        return current;
    }

    public static void set(String traceId) {
        if (traceId == null || traceId.isEmpty()) {
            MDC.remove(MDC_KEY);
        } else {
            MDC.put(MDC_KEY, traceId);
        }
    }

    public static void clear() {
        MDC.remove(MDC_KEY);
    }

    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
