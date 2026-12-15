package com.bank.agent.governance.agui;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AG-UI 协议事件（对齐官方 events 规范的字段名）。
 *
 * <p>事件是"类型 + 载荷 + 可选基础字段"的扁平 JSON。构造时即写入 type/timestamp，
 * 用 {@link #meta(String, Object)} 追加 metadata（治理层用它带 traceId、token usage、
 * 技能版本等可观测信息）。{@link #toSse()} 输出标准 SSE data 帧。</p>
 */
public final class AguiEvent {

    private final Map<String, Object> fields = new LinkedHashMap<>();

    public AguiEvent(String type) {
        fields.put("type", type);
        fields.put("timestamp", java.time.Instant.now().toString());
    }

    public AguiEvent field(String key, Object value) {
        if (value != null) fields.put(key, value);
        return this;
    }

    @SuppressWarnings("unchecked")
    public AguiEvent meta(String key, Object value) {
        Object raw = fields.computeIfAbsent("metadata", k -> new LinkedHashMap<String, Object>());
        ((Map<String, Object>) raw).put(key, value);
        return this;
    }

    public String type() {
        return String.valueOf(fields.get("type"));
    }

    public Map<String, Object> fields() {
        return fields;
    }

    /** 输出标准 SSE 帧：每个事件一行 data:，帧间空行。 */
    public String toSse(String json) {
        return "data: " + json + "\n\n";
    }

    // ===== 事件工厂：生命周期 =====

    public static AguiEvent runStarted(String threadId, String runId) {
        return new AguiEvent("RUN_STARTED").field("threadId", threadId).field("runId", runId);
    }

    /** outcome: success / interrupt / error（error 用 RUN_ERROR，不走这里）。 */
    public static AguiEvent runFinished(String outcome, Object interrupts, Object result) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("type", outcome);
        if (interrupts != null) o.put("interrupts", interrupts);
        return new AguiEvent("RUN_FINISHED").field("outcome", o).field("result", result);
    }

    public static AguiEvent runError(String message, String code) {
        return new AguiEvent("RUN_ERROR").field("message", message).field("code", code);
    }

    // ===== 事件工厂：文本消息流 =====

    public static AguiEvent textStart(String messageId, String role) {
        return new AguiEvent("TEXT_MESSAGE_START")
                .field("messageId", messageId).field("role", role);
    }

    public static AguiEvent textContent(String messageId, String delta) {
        return new AguiEvent("TEXT_MESSAGE_CONTENT")
                .field("messageId", messageId).field("delta", delta);
    }

    public static AguiEvent textEnd(String messageId) {
        return new AguiEvent("TEXT_MESSAGE_END").field("messageId", messageId);
    }

    // ===== 事件工厂：步骤边界 =====

    public static AguiEvent stepStarted(String stepName) {
        return new AguiEvent("STEP_STARTED").field("stepName", stepName);
    }

    public static AguiEvent stepFinished(String stepName) {
        return new AguiEvent("STEP_FINISHED").field("stepName", stepName);
    }

    // ===== 事件工厂：状态同步 =====

    public static AguiEvent stateSnapshot(Map<String, Object> snapshot) {
        return new AguiEvent("STATE_SNAPSHOT").field("snapshot", snapshot);
    }

    /** delta: RFC 6902 JSON Patch 操作数组。 */
    public static AguiEvent stateDelta(java.util.List<Map<String, Object>> delta) {
        return new AguiEvent("STATE_DELTA").field("delta", delta);
    }
}
