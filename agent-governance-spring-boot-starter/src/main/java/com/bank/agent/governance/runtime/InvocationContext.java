package com.bank.agent.governance.runtime;

import com.bank.agent.governance.common.RiskLevel;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import org.slf4j.MDC;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次调用的共享上下文。跨 Hook 传递身份、决策、阶段耗时与业务结果，
 * 同时保证日志用的 traceId/spanId 不依赖 Servlet 线程 MDC（可跨异步线程）。
 */
public class InvocationContext {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final String agentId;
    private final String scenario;
    private final String query;
    private final String sessionId;
    private final List<String> skills;
    private final String tenantId;
    private final String userId;
    private final String channel;
    private final String traceId;
    private final String spanId;
    private final long startNanos = System.nanoTime();
    private final Map<String, Object> attributes = new LinkedHashMap<>();
    private final Map<String, Long> stageMarks = new LinkedHashMap<>();
    private final Map<String, Long> stageTimingsMs = new LinkedHashMap<>();

    private Object value;
    private Throwable error;
    private boolean blocked;
    private String blockReason;
    private String intentId;
    private String skillId;
    private String toolName;
    private String decision = "PENDING";
    private RiskLevel risk = RiskLevel.LOW;
    private long tokens;
    private String model;

    public InvocationContext(InvocationRequest request) {
        this.agentId = request.getAgentId();
        this.scenario = request.getScenario();
        this.query = request.getQuery();
        this.sessionId = request.getSessionId();
        this.skills = new ArrayList<>(request.getSkills());
        this.attributes.putAll(request.getAttributes());

        AgentContext ctx = AgentContextHolder.get();
        this.tenantId = ctx == null ? null : ctx.tenantId();
        this.userId = ctx == null ? null : ctx.userId();
        this.channel = ctx == null ? null : ctx.channel();
        this.traceId = resolveTraceId(ctx);
        this.spanId = randomHex(8);
        putMdc("traceId", this.traceId);
        putMdc("spanId", this.spanId);
    }

    private static String resolveTraceId(AgentContext ctx) {
        if (ctx != null && ctx.traceId() != null && !ctx.traceId().isBlank()) {
            return ctx.traceId();
        }
        String fromMdc = MDC.get(AgentContextHolder.MDC_TRACE);
        if (fromMdc != null && !fromMdc.isBlank()) {
            return fromMdc;
        }
        return randomHex(16);
    }

    private static String randomHex(int bytes) {
        byte[] raw = new byte[bytes];
        RANDOM.nextBytes(raw);
        return HexFormat.of().formatHex(raw);
    }

    private static void putMdc(String key, String value) {
        if (value != null) {
            MDC.put(key, value);
        }
    }

    /** 记录阶段开始时间戳，供 ObservabilityHook 计算各阶段耗时。 */
    public void stage(String name) {
        stageMarks.put(name, System.nanoTime());
    }

    public Map<String, Long> getStageTimingsMs() {
        return stageTimingsMs;
    }

    /** 计算已标记阶段之间的耗时，最后一个阶段到当前时刻。 */
    public void finish() {
        List<Map.Entry<String, Long>> marks = new ArrayList<>(stageMarks.entrySet());
        for (int i = 0; i < marks.size(); i++) {
            long from = marks.get(i).getValue();
            long to = i + 1 < marks.size() ? marks.get(i + 1).getValue() : System.nanoTime();
            stageTimingsMs.put(marks.get(i).getKey(), (to - from) / 1_000_000);
        }
    }

    public long latencyMs() {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    public void markBlocked(String reason) {
        this.blocked = true;
        this.blockReason = reason;
        this.decision = "BLOCKED";
    }

    @SuppressWarnings("unchecked")
    public <T> T getAttribute(String key, Class<T> type) {
        Object value = attributes.get(key);
        return value == null ? null : type.isInstance(value) ? (T) value : null;
    }

    public void setAttribute(String key, Object value) {
        attributes.put(key, value);
    }

    public String getAgentId() { return agentId; }
    public String getScenario() { return scenario; }
    public String getQuery() { return query; }
    public String getSessionId() { return sessionId; }
    public List<String> getSkills() { return skills; }
    public String getTenantId() { return tenantId; }
    public String getUserId() { return userId; }
    public String getChannel() { return channel; }
    public String getTraceId() { return traceId; }
    public String getSpanId() { return spanId; }
    public Object getValue() { return value; }
    public void setValue(Object value) { this.value = value; }
    public Throwable getError() { return error; }
    public void setError(Throwable error) { this.error = error; }
    public boolean isBlocked() { return blocked; }
    public String getBlockReason() { return blockReason; }
    public String getIntentId() { return intentId; }
    public void setIntentId(String intentId) { this.intentId = intentId; }
    public String getSkillId() { return skillId; }
    public void setSkillId(String skillId) { this.skillId = skillId; }
    public String getToolName() { return toolName; }
    public void setToolName(String toolName) { this.toolName = toolName; }
    public String getDecision() { return decision; }
    public void setDecision(String decision) { this.decision = decision; }
    public RiskLevel getRisk() { return risk; }
    public void setRisk(RiskLevel risk) { this.risk = risk; }
    public long getTokens() { return tokens; }
    public void setTokens(long tokens) { this.tokens = tokens; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public Collection<Object> getAttributes() { return attributes.values(); }
    public Map<String, Object> getAttributeMap() { return attributes; }
}
