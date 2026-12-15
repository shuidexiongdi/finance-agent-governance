package com.bank.agent.governance.eval;

import com.bank.agent.governance.common.RiskLevel;

import java.util.List;
import java.util.Map;

/**
 * 一次评测执行的真实观测值，按 FinXVantage 式四维度组织：
 * 1) 最终响应（verdict/summary）；2) 单步决策（decisionPath、intent、skill）；
 * 3) 任务轨迹（toolCalls、stageTimings）；4) 推理依据（reasoning、traceId 可回放）。
 *
 * tenantId/intentId 属于执行上下文，随观测一起带到评测样本，避免落库时缺失租户与意图。
 */
public record EvalObservation(
        String verdict,
        String summary,
        RiskLevel risk,
        String skill,
        boolean complianceReject,
        boolean blocked,
        String blockReason,
        boolean approvalRequired,
        String approvalId,
        String traceId,
        long latencyMs,
        double cost,
        String decisionPath,
        List<String> toolCalls,
        Map<String, Long> stageTimingsMs,
        String reasoning,
        String tenantId,
        String intentId) {

    /** 兼容旧调用：不带执行上下文 tenant/intent。 */
    public EvalObservation(String verdict, String summary, RiskLevel risk, String skill,
                           boolean complianceReject, boolean blocked, String blockReason,
                           boolean approvalRequired, String approvalId, String traceId,
                           long latencyMs, double cost, String decisionPath,
                           List<String> toolCalls, Map<String, Long> stageTimingsMs,
                           String reasoning) {
        this(verdict, summary, risk, skill, complianceReject, blocked, blockReason,
                approvalRequired, approvalId, traceId, latencyMs, cost, decisionPath,
                toolCalls, stageTimingsMs, reasoning, null, null);
    }

    public EvalObservation {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        stageTimingsMs = stageTimingsMs == null ? Map.of() : Map.copyOf(stageTimingsMs);
    }
}
