package com.bank.agent.governance.eval;

/** 分层评测指标：按 category / riskLevel / split 等维度切片，避免总分掩盖高风险失败。 */
public record EvalSliceMetric(
        String dimension,
        String value,
        int total,
        int passed,
        int failed,
        double accuracy) {
}
