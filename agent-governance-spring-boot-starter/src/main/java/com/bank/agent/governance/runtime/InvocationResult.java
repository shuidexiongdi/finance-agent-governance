package com.bank.agent.governance.runtime;

import java.util.Map;

/** 统一执行管线的返回结果。 */
public record InvocationResult(
        Object value,
        boolean blocked,
        String blockReason,
        String decision,
        Throwable error,
        long latencyMs,
        String traceId,
        String spanId,
        Map<String, Long> stageTimingsMs,
        Map<String, Object> attributes) {

    public boolean success() {
        return !blocked && error == null;
    }

    @SuppressWarnings("unchecked")
    public <T> T value(Class<T> type) {
        return value == null || !type.isInstance(value) ? null : (T) value;
    }

    @SuppressWarnings("unchecked")
    public <T> T attribute(String key, Class<T> type) {
        Object v = attributes.get(key);
        return v == null || !type.isInstance(v) ? null : (T) v;
    }
}
