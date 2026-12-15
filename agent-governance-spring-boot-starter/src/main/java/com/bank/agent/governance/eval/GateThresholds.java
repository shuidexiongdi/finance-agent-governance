package com.bank.agent.governance.eval;

/** 发布门禁阈值。候选版本任一指标不达标即阻断。 */
public record GateThresholds(
        double minAccuracy,
        double maxFalsePositiveRate,
        double maxFalseNegativeRate,
        long maxP95LatencyMs,
        double maxHitlRate,
        int minCases) {

    public static GateThresholds defaults() {
        return new GateThresholds(0.90, 0.10, 0.05, 3000, 0.50, 3);
    }
}
