package com.bank.agent.governance.eval;

/** 评测报告核心指标：准确率、误报/漏报、HITL 率、P95 耗时与成本。 */
public record EvalMetrics(
        int total,
        int passed,
        int failed,
        int humanReview,
        double accuracy,
        double falsePositiveRate,
        double falseNegativeRate,
        double hitlRate,
        long avgLatencyMs,
        long p95LatencyMs,
        double totalCost,
        long approvalCount) {
}
