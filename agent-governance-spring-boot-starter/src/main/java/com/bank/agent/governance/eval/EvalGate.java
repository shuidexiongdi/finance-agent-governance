package com.bank.agent.governance.eval;

import java.util.ArrayList;
import java.util.List;

/**
 * 发布门禁：候选报告相对基线做版本对比，并按阈值判定是否可发布。
 * 典型用法：故意改坏规则后跑 v2，门禁应阻断。
 */
public class EvalGate {

    private final GateThresholds thresholds;

    public EvalGate(GateThresholds thresholds) {
        this.thresholds = thresholds;
    }

    public GateResult evaluate(EvalReport baseline, EvalReport candidate) {
        List<String> violations = new ArrayList<>();
        List<String> comparisons = new ArrayList<>();
        EvalMetrics b = baseline.getMetrics();
        EvalMetrics c = candidate.getMetrics();

        if (c.total() < thresholds.minCases()) {
            violations.add("样本量不足: " + c.total() + " < " + thresholds.minCases());
        }
        check(comparisons, violations, "准确率", b.accuracy(), c.accuracy(),
                v -> v >= thresholds.minAccuracy(), ">= " + thresholds.minAccuracy());
        check(comparisons, violations, "误报率", b.falsePositiveRate(), c.falsePositiveRate(),
                v -> v <= thresholds.maxFalsePositiveRate(), "<= " + thresholds.maxFalsePositiveRate());
        check(comparisons, violations, "漏报率", b.falseNegativeRate(), c.falseNegativeRate(),
                v -> v <= thresholds.maxFalseNegativeRate(), "<= " + thresholds.maxFalseNegativeRate());
        check(comparisons, violations, "P95耗时(ms)", b.p95LatencyMs(), c.p95LatencyMs(),
                v -> v <= thresholds.maxP95LatencyMs(), "<= " + thresholds.maxP95LatencyMs());
        check(comparisons, violations, "人工复核率", b.hitlRate(), c.hitlRate(),
                v -> v <= thresholds.maxHitlRate(), "<= " + thresholds.maxHitlRate());

        if (c.accuracy() < b.accuracy()) {
            violations.add(String.format("准确率相对基线下降: %.3f -> %.3f", b.accuracy(), c.accuracy()));
        }
        return new GateResult(violations.isEmpty(), baseline.getId(), candidate.getId(),
                baseline.getVersion(), candidate.getVersion(), violations, comparisons,
                java.time.Instant.now());
    }

    private void check(List<String> comparisons, List<String> violations, String name,
                       double baseline, double candidate,
                       java.util.function.DoublePredicate validator, String thresholdDesc) {
        comparisons.add(String.format("%s: 基线=%.4f 候选=%.4f 阈值=%s", name, baseline, candidate, thresholdDesc));
        if (!validator.test(candidate)) {
            violations.add(String.format("%s 不达标: 候选=%.4f 阈值=%s", name, candidate, thresholdDesc));
        }
    }
}
