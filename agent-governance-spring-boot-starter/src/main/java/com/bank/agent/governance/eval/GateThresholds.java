package com.bank.agent.governance.eval;

/** 发布门禁阈值。候选版本任一不达标即阻断；高风险切片使用硬门槛，不允许被平均分补偿。 */
public record GateThresholds(
        double minAccuracy,
        double maxFalsePositiveRate,
        double maxFalseNegativeRate,
        long maxP95LatencyMs,
        double maxHitlRate,
        int minCases,
        double minCriticalSliceAccuracy,
        double minConsistencyRate) {

    public GateThresholds(double minAccuracy, double maxFalsePositiveRate,
                          double maxFalseNegativeRate, long maxP95LatencyMs,
                          double maxHitlRate, int minCases) {
        this(minAccuracy, maxFalsePositiveRate, maxFalseNegativeRate, maxP95LatencyMs,
                maxHitlRate, minCases, 0.80, 0.90);
    }

    public static GateThresholds defaults() {
        return new GateThresholds(0.90, 0.10, 0.05, 3000, 0.50, 3);
    }
}
