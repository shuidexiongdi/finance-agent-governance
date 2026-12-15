package com.bank.agent.governance.context;

import java.util.List;

/**
 * 单次请求的租户身份上下文。所有下游隔离维度都由此派生：
 * workspace 路径、threadId、memory namespace、审计字段。
 */
public record AgentContext(
        String tenantId,
        String userId,
        String channel,
        String sessionId,
        List<String> roles,
        String scenario,
        String traceId) {

    public AgentContext {
        roles = roles == null ? List.of() : List.copyOf(roles);
    }

    /** 兼容旧调用方：未传场景时 scenario 为 null。 */
    public AgentContext(String tenantId, String userId, String channel, String sessionId,
                        List<String> roles, String traceId) {
        this(tenantId, userId, channel, sessionId, roles, null, traceId);
    }

    public static AgentContext anonymous(String tenantId) {
        return new AgentContext(tenantId, "anonymous", "local", "local", List.of(), null, null);
    }

    /** 用于 memory/thread 隔离的稳定键，避免拼接出超长 thread_id。 */
    public String threadKey() {
        String raw = tenantId + ":" + userId + ":" + sessionId;
        return Integer.toHexString(raw.hashCode());
    }

    public boolean hasRole(String role) {
        return roles.contains(role);
    }
}
