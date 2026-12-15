package com.bank.agent.governance.audit;

import com.bank.agent.governance.common.RiskLevel;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;

import java.time.Instant;

/**
 * 审计事件最小字段集。每条日志携带 traceId + tenant/user/session + 决策路径 + 工具调用摘要。
 */
public class AuditEvent {

    private String traceId;
    private String tenantId;
    private String userId;
    private String channel;
    private String sessionId;
    private String scenario;
    private String action;
    private String intentId;
    private String decisionPath;
    private String skillId;
    private String toolName;
    private String argsDigest;
    private String resultDigest;
    private RiskLevel risk = RiskLevel.LOW;
    private long latencyMs;
    private int tokens;
    private String model;
    private String decision;
    private Instant createdAt = Instant.now();

    /** 用当前请求上下文填充身份字段，避免每个调用点手写。 */
    public static AuditEvent of(String action) {
        AuditEvent event = new AuditEvent();
        event.action = action;
        AgentContext ctx = AgentContextHolder.get();
        if (ctx != null) {
            event.tenantId = ctx.tenantId();
            event.userId = ctx.userId();
            event.channel = ctx.channel();
            event.sessionId = ctx.sessionId();
            event.traceId = ctx.traceId();
        }
        return event;
    }

    // ---- getters / setters（fluent）----

    public String getTraceId() { return traceId; }
    public AuditEvent traceId(String v) { this.traceId = v; return this; }
    public String getTenantId() { return tenantId; }
    public AuditEvent tenantId(String v) { this.tenantId = v; return this; }
    public String getUserId() { return userId; }
    public AuditEvent userId(String v) { this.userId = v; return this; }
    public String getChannel() { return channel; }
    public AuditEvent channel(String v) { this.channel = v; return this; }
    public String getSessionId() { return sessionId; }
    public AuditEvent sessionId(String v) { this.sessionId = v; return this; }
    public String getScenario() { return scenario; }
    public AuditEvent scenario(String v) { this.scenario = v; return this; }
    public String getAction() { return action; }
    public AuditEvent action(String v) { this.action = v; return this; }
    public String getIntentId() { return intentId; }
    public AuditEvent intentId(String v) { this.intentId = v; return this; }
    public String getDecisionPath() { return decisionPath; }
    public AuditEvent decisionPath(String v) { this.decisionPath = v; return this; }
    public String getSkillId() { return skillId; }
    public AuditEvent skillId(String v) { this.skillId = v; return this; }
    public String getToolName() { return toolName; }
    public AuditEvent toolName(String v) { this.toolName = v; return this; }
    public String getArgsDigest() { return argsDigest; }
    public AuditEvent argsDigest(String v) { this.argsDigest = v; return this; }
    public String getResultDigest() { return resultDigest; }
    public AuditEvent resultDigest(String v) { this.resultDigest = v; return this; }
    public RiskLevel getRisk() { return risk; }
    public AuditEvent risk(RiskLevel v) { this.risk = v; return this; }
    public long getLatencyMs() { return latencyMs; }
    public AuditEvent latencyMs(long v) { this.latencyMs = v; return this; }
    public int getTokens() { return tokens; }
    public AuditEvent tokens(int v) { this.tokens = v; return this; }
    public String getModel() { return model; }
    public AuditEvent model(String v) { this.model = v; return this; }
    public String getDecision() { return decision; }
    public AuditEvent decision(String v) { this.decision = v; return this; }
    public Instant getCreatedAt() { return createdAt; }
    public AuditEvent createdAt(Instant v) { this.createdAt = v; return this; }
}
