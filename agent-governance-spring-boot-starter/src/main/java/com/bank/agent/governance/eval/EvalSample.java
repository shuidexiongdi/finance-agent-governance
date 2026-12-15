package com.bank.agent.governance.eval;

import com.bank.agent.governance.common.RiskLevel;

import java.time.Instant;

/** 评测样本：准确性、合规拒答、工具调用正确率、拒答边界都从这里统计。 */
public record EvalSample(
        String scenario,
        String tenantId,
        String query,
        String intentId,
        String expectedSkill,
        String actualSkill,
        boolean success,
        boolean complianceReject,
        RiskLevel risk,
        long latencyMs,
        double cost,
        Instant createdAt) {

    public static EvalSample of(String scenario, String query, String actualSkill,
                                boolean success, long latencyMs) {
        return new EvalSample(scenario, null, query, null, null, actualSkill,
                success, false, RiskLevel.LOW, latencyMs, 0.0, Instant.now());
    }

    /** 完整字段工厂：调用方应显式传入租户、意图、风险与合规拒绝标记。 */
    public static EvalSample of(String scenario, String tenantId, String query, String intentId,
                                String expectedSkill, String actualSkill, boolean success,
                                boolean complianceReject, RiskLevel risk, long latencyMs,
                                double cost, Instant createdAt) {
        return new EvalSample(scenario, tenantId, query, intentId, expectedSkill, actualSkill,
                success, complianceReject, risk, latencyMs, cost, createdAt);
    }
}
