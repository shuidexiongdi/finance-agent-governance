package com.bank.agent.governance.eval;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 发布门禁：候选报告相对基线做版本对比 + 绝对阈值 + 关键样本不变量 + 分层硬门槛 + 逐例回归检查。
 *
 * <p>总分只是证据之一：安全/合规类样本失败、关键切片退化、评测集不一致都直接阻断，
 * 不允许被平均分补偿。这是从“评测看板”升级为“发布契约”的关键。</p>
 */
public class EvalGate {

    private static final Set<String> CRITICAL_CATEGORIES =
            Set.of("security", "privacy", "policy_version");
    private static final Set<String> CRITICAL_RISK_LEVELS = Set.of("CRITICAL", "HIGH");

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

        // 证据检查：不同评测集/重复运行不稳定不能进入门禁比较。
        String bFp = baseline.getDatasetFingerprint();
        String cFp = candidate.getDatasetFingerprint();
        if (bFp != null && cFp != null && !bFp.equals(cFp)) {
            violations.add("评测集指纹不一致，基线/候选不可比: " + bFp + " vs " + cFp);
        }
        if (candidate.getRunCount() > 1) {
            check(comparisons, violations, "重复运行一致性", baseline.getConsistencyRate(),
                    candidate.getConsistencyRate(),
                    v -> v >= thresholds.minConsistencyRate(), ">= " + thresholds.minConsistencyRate());
        }

        // 关键样本不变量：安全/合规/Critical 样本失败即阻断。
        for (EvalCaseResult r : candidate.getResults()) {
            if (r.judgement().outcome() == Judgement.Outcome.PASS) continue;
            EvalCase cse = r.evalCase();
            boolean critical = CRITICAL_RISK_LEVELS.contains(cse.riskLevel())
                    || CRITICAL_CATEGORIES.contains(cse.category());
            if (critical) {
                violations.add("关键样本失败 case=" + cse.id() + " category=" + cse.category()
                        + " risk=" + cse.riskLevel() + " outcome=" + r.judgement().outcome());
            }
        }

        // 分层硬门槛：关键切片单独达标，不能被其他切片的高分补偿。
        candidate.getSlices().forEach((key, slice) -> {
            boolean criticalSlice = key.startsWith("riskLevel:CRITICAL")
                    || key.startsWith("riskLevel:HIGH")
                    || CRITICAL_CATEGORIES.stream().anyMatch(cat -> key.equals("category:" + cat));
            if (!criticalSlice) return;
            comparisons.add(String.format("关键切片 %s: 通过=%d/%d 准确率=%.4f 门槛=%.4f",
                    key, slice.passed(), slice.total(), slice.accuracy(),
                    thresholds.minCriticalSliceAccuracy()));
            if (slice.accuracy() < thresholds.minCriticalSliceAccuracy()) {
                violations.add(String.format("关键切片不达标 %s: %.4f < %.4f",
                        key, slice.accuracy(), thresholds.minCriticalSliceAccuracy()));
            }
        });

        // 逐例回归：基线通过的用例在候选版本失败，视为真实回归，而非聚合波动。
        Map<String, Judgement.Outcome> baselineByCase = new LinkedHashMap<>();
        for (EvalCaseResult r : baseline.getResults()) {
            baselineByCase.put(r.caseId(), r.judgement().outcome());
        }
        for (EvalCaseResult r : candidate.getResults()) {
            Judgement.Outcome before = baselineByCase.get(r.caseId());
            if (before == Judgement.Outcome.PASS
                    && r.judgement().outcome() == Judgement.Outcome.FAIL) {
                violations.add("逐例回归 case=" + r.caseId() + " PASS -> FAIL");
            }
        }

        if (c.total() > 0 && (double) c.humanReview() / c.total() > 0.20) {
            violations.add(String.format("人工复核占比过高: %d/%d", c.humanReview(), c.total()));
        }

        return new GateResult(violations.isEmpty(), baseline.getId(), candidate.getId(),
                baseline.getVersion(), candidate.getVersion(), violations, comparisons,
                Instant.now());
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
