package com.bank.agent.governance.observability;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** 结构化业务事件。只携带摘要/标识，不携带原始业务文本。 */
public class BizEvent {

    private LayerType layer = LayerType.EXECUTION;
    private String event;
    private String traceId;
    private String spanId;
    private String tenantId;
    private String userId;
    private String sessionId;
    private String scenario;
    private String agentId;
    private String skillId;
    private String toolName;
    private long latencyMs;
    private long tokens;
    private boolean success = true;
    private String errorCode;
    private String message;
    private Instant createdAt = Instant.now();
    private final Map<String, Object> attributes = new LinkedHashMap<>();

    public static BizEvent of(LayerType layer, String event) {
        BizEvent e = new BizEvent();
        e.layer = layer;
        e.event = event;
        return e;
    }

    public LayerType getLayer() { return layer; }
    public BizEvent layer(LayerType v) { this.layer = v; return this; }
    public String getEvent() { return event; }
    public BizEvent event(String v) { this.event = v; return this; }
    public String getTraceId() { return traceId; }
    public BizEvent traceId(String v) { this.traceId = v; return this; }
    public String getSpanId() { return spanId; }
    public BizEvent spanId(String v) { this.spanId = v; return this; }
    public String getTenantId() { return tenantId; }
    public BizEvent tenantId(String v) { this.tenantId = v; return this; }
    public String getUserId() { return userId; }
    public BizEvent userId(String v) { this.userId = v; return this; }
    public String getSessionId() { return sessionId; }
    public BizEvent sessionId(String v) { this.sessionId = v; return this; }
    public String getScenario() { return scenario; }
    public BizEvent scenario(String v) { this.scenario = v; return this; }
    public String getAgentId() { return agentId; }
    public BizEvent agentId(String v) { this.agentId = v; return this; }
    public String getSkillId() { return skillId; }
    public BizEvent skillId(String v) { this.skillId = v; return this; }
    public String getToolName() { return toolName; }
    public BizEvent toolName(String v) { this.toolName = v; return this; }
    public long getLatencyMs() { return latencyMs; }
    public BizEvent latencyMs(long v) { this.latencyMs = v; return this; }
    public long getTokens() { return tokens; }
    public BizEvent tokens(long v) { this.tokens = v; return this; }
    public boolean isSuccess() { return success; }
    public BizEvent success(boolean v) { this.success = v; return this; }
    public String getErrorCode() { return errorCode; }
    public BizEvent errorCode(String v) { this.errorCode = v; return this; }
    public String getMessage() { return message; }
    public BizEvent message(String v) { this.message = v; return this; }
    public Instant getCreatedAt() { return createdAt; }
    public BizEvent createdAt(Instant v) { this.createdAt = v; return this; }
    public Map<String, Object> getAttributes() { return attributes; }
    public BizEvent attribute(String key, Object value) { this.attributes.put(key, value); return this; }
}
