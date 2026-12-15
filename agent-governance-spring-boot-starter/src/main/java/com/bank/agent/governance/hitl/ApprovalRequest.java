package com.bank.agent.governance.hitl;

import com.bank.agent.governance.common.RiskLevel;

import java.time.Instant;

/** 挂起中的审批请求，存于 Redis，审批回调后恢复执行。 */
public class ApprovalRequest {

    private String id;
    private String tenantId;
    private String userId;
    private String sessionId;
    private String scenario;
    private String traceId;
    private String threadKey;
    private String tool;
    private String argsDigest;
    private String reason;
    private RiskLevel risk;
    private String approverRole;
    private ApprovalStatus status;
    private String decidedBy;
    private Instant createdAt;
    private Instant expiresAt;
    private Instant decidedAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public String getScenario() { return scenario; }
    public void setScenario(String scenario) { this.scenario = scenario; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
    public String getThreadKey() { return threadKey; }
    public void setThreadKey(String threadKey) { this.threadKey = threadKey; }
    public String getTool() { return tool; }
    public void setTool(String tool) { this.tool = tool; }
    public String getArgsDigest() { return argsDigest; }
    public void setArgsDigest(String argsDigest) { this.argsDigest = argsDigest; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public RiskLevel getRisk() { return risk; }
    public void setRisk(RiskLevel risk) { this.risk = risk; }
    public String getApproverRole() { return approverRole; }
    public void setApproverRole(String approverRole) { this.approverRole = approverRole; }
    public ApprovalStatus getStatus() { return status; }
    public void setStatus(ApprovalStatus status) { this.status = status; }
    public String getDecidedBy() { return decidedBy; }
    public void setDecidedBy(String decidedBy) { this.decidedBy = decidedBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }
}
