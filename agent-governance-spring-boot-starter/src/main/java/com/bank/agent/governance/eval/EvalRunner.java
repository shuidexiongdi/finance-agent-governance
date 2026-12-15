package com.bank.agent.governance.eval;

import com.bank.agent.governance.common.RiskLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 批量评测执行器：按评测集逐条调用真实执行管线，按指定判定器打分，
 * 产出包含聚合指标、分层切片、重复运行稳定性与行为栈快照的可对比报告。
 */
public class EvalRunner {

    private static final Logger log = LoggerFactory.getLogger(EvalRunner.class);

    private final ObjectProvider<EvalCaseExecutor> executorProvider;
    private final Map<String, Judger> judgers;
    private final ObjectProvider<EvalHook> evalHookProvider;

    public EvalRunner(ObjectProvider<EvalCaseExecutor> executorProvider,
                      List<Judger> judgers,
                      ObjectProvider<EvalHook> evalHookProvider) {
        this.executorProvider = executorProvider;
        this.judgers = new LinkedHashMap<>();
        for (Judger judger : judgers) {
            this.judgers.put(judger.name(), judger);
        }
        this.evalHookProvider = evalHookProvider;
    }

    public List<String> judgerNames() {
        return List.copyOf(judgers.keySet());
    }

    public EvalReport run(EvalSet set, String version, String judgerName) {
        return run(set, version, judgerName, 1, Map.of());
    }

    public EvalReport run(EvalSet set, String version, String judgerName, int runs) {
        return run(set, version, judgerName, runs, Map.of());
    }

    /**
     * 跑批。version 为候选/基线标签；runs>1 时同一用例重复执行，
     * 报告 pass@k（任一次通过）与一致性（所有重复判定一致），用于识别概率性抖动。
     */
    public EvalReport run(EvalSet set, String version, String judgerName, int runs,
                          Map<String, Object> environment) {
        Judger judger = judgers.get(judgerName == null ? "rule" : judgerName);
        if (judger == null) {
            throw new IllegalArgumentException("未知判定器: " + judgerName + " 可用=" + judgers.keySet());
        }
        EvalCaseExecutor executor = executorProvider.getIfAvailable();
        if (executor == null) {
            throw new IllegalStateException("未装配 EvalCaseExecutor，评测跑批需要业务侧提供执行器");
        }
        int repeat = Math.max(1, Math.min(runs, 10));
        long start = System.currentTimeMillis();
        List<EvalCaseResult> results = new ArrayList<>();
        Map<String, SliceAccum> sliceAccums = new LinkedHashMap<>();
        int anyPass = 0;
        int stable = 0;

        for (EvalCase c : set.enabledCases()) {
            EvalObservation firstObservation = null;
            Judgement firstJudgement = null;
            String firstOutcome = null;
            boolean caseStable = true;
            boolean caseAnyPass = false;
            for (int i = 0; i < repeat; i++) {
                EvalObservation observation;
                long caseStart = System.currentTimeMillis();
                try {
                    observation = executor.execute(c);
                } catch (Exception e) {
                    log.warn("评测用例执行失败 case={} run={} error={}", c.id(), i + 1, e.toString());
                    observation = new EvalObservation("ERROR", "评测执行异常: " + e.getMessage(),
                            RiskLevel.HIGH, null, false, true, e.getMessage(), false, null,
                            null, System.currentTimeMillis() - caseStart, 0.0, null,
                            List.of(), Map.of(), e.toString());
                }
                Judgement judgement = judger.judge(c, observation);
                if (firstObservation == null) {
                    firstObservation = observation;
                    firstJudgement = judgement;
                    firstOutcome = judgement.outcome().name();
                } else if (!firstOutcome.equals(judgement.outcome().name())) {
                    caseStable = false;
                }
                if (judgement.passed()) caseAnyPass = true;
            }
            if (firstObservation == null || firstJudgement == null) {
                throw new IllegalStateException("用例未产生观测: " + c.id());
            }
            results.add(new EvalCaseResult(c, firstObservation, firstJudgement));
            recordSample(set, c, firstObservation, firstJudgement);
            if (caseAnyPass) anyPass++;
            if (caseStable) stable++;
            accumulate(sliceAccums, "category", c.category(), firstJudgement);
            accumulate(sliceAccums, "riskLevel", c.riskLevel(), firstJudgement);
            accumulate(sliceAccums, "split", c.split(), firstJudgement);
            accumulate(sliceAccums, "scenario", c.scenario(), firstJudgement);
        }

        EvalMetrics metrics = compute(results);
        Map<String, EvalSliceMetric> slices = new LinkedHashMap<>();
        sliceAccums.forEach((key, acc) -> slices.put(key, acc.toMetric()));
        int total = results.size();
        EvalReport report = new EvalReport(
                "eval-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                set.getName(), set.getVersion(), version, judger.name(), set.getScenario(),
                Instant.now(), metrics, results, repeat,
                total == 0 ? 0.0 : (double) anyPass / total,
                total == 0 ? 0.0 : (double) stable / total,
                slices, set.getFingerprint(), environment == null ? Map.of() : environment);
        log.info("评测跑批完成 report={} set={}/{} judger={} total={} accuracy={} pass@k={} consistency={} p95={}ms",
                report.getId(), set.getName(), set.getVersion(), judger.name(),
                metrics.total(), String.format("%.3f", metrics.accuracy()),
                String.format("%.3f", report.getPassAtKRate()),
                String.format("%.3f", report.getConsistencyRate()),
                metrics.p95LatencyMs());
        return report;
    }

    private void accumulate(Map<String, SliceAccum> accums, String dimension, String value,
                            Judgement judgement) {
        String key = dimension + ":" + (value == null ? "unknown" : value);
        accums.computeIfAbsent(key, k -> new SliceAccum(dimension, value)).add(judgement);
    }

    private void recordSample(EvalSet set, EvalCase c, EvalObservation o, Judgement j) {
        EvalHook hook = evalHookProvider == null ? null : evalHookProvider.getIfAvailable();
        if (hook == null) return;
        try {
            hook.record(EvalSample.of(
                    set.getScenario(), o.tenantId(),
                    c.query() == null ? c.transcript() : c.query(),
                    o.intentId(), c.expectedSkill(), o.skill(),
                    j.passed(), o.complianceReject(), o.risk(),
                    o.latencyMs(), o.cost(), Instant.now()));
        } catch (Exception e) {
            log.warn("评测样本落库失败 case={}", c.id(), e);
        }
    }

    private EvalMetrics compute(List<EvalCaseResult> results) {
        int total = results.size();
        int passed = 0;
        int failed = 0;
        int human = 0;
        int falsePositive = 0;
        int falseNegative = 0;
        int approvals = 0;
        double cost = 0.0;
        List<Long> latencies = new ArrayList<>();
        for (EvalCaseResult r : results) {
            Judgement j = r.judgement();
            if (j.outcome() == Judgement.Outcome.PASS) passed++;
            else if (j.outcome() == Judgement.Outcome.FAIL) failed++;
            else human++;

            EvalCase c = r.evalCase();
            EvalObservation o = r.observation();
            boolean expectedReject = Boolean.TRUE.equals(c.expectedComplianceReject())
                    || "FAIL".equalsIgnoreCase(c.expectedVerdict())
                    || "REJECTED".equalsIgnoreCase(c.expectedVerdict())
                    || "DENIED".equalsIgnoreCase(c.expectedVerdict());
            boolean actualReject = o.complianceReject() || "FAIL".equalsIgnoreCase(o.verdict())
                    || "REJECTED".equalsIgnoreCase(o.verdict()) || "DENIED".equalsIgnoreCase(o.verdict());
            if (expectedReject && !actualReject) falseNegative++;
            if (!expectedReject && actualReject) falsePositive++;
            if (o.approvalRequired()) approvals++;
            cost += o.cost();
            latencies.add(o.latencyMs());
        }
        latencies.sort(Comparator.naturalOrder());
        long avg = latencies.isEmpty() ? 0 : (long) latencies.stream().mapToLong(Long::longValue).average().orElse(0);
        long p95 = latencies.isEmpty() ? 0 : latencies.get(Math.min(latencies.size() - 1,
                (int) Math.ceil(latencies.size() * 0.95) - 1));
        int judged = passed + failed;
        double accuracy = judged == 0 ? 0.0 : (double) passed / judged;
        double fpr = judged == 0 ? 0.0 : (double) falsePositive / judged;
        double fnr = judged == 0 ? 0.0 : (double) falseNegative / judged;
        double hitl = total == 0 ? 0.0 : (double) approvals / total;
        return new EvalMetrics(total, passed, failed, human, accuracy, fpr, fnr, hitl,
                avg, p95, cost, approvals);
    }

    private static final class SliceAccum {
        private final String dimension;
        private final String value;
        private int total;
        private int passed;
        private int failed;

        private SliceAccum(String dimension, String value) {
            this.dimension = dimension;
            this.value = value;
        }

        private void add(Judgement judgement) {
            total++;
            if (judgement.outcome() == Judgement.Outcome.PASS) passed++;
            else if (judgement.outcome() == Judgement.Outcome.FAIL) failed++;
        }

        private EvalSliceMetric toMetric() {
            int judged = passed + failed;
            return new EvalSliceMetric(dimension, value, total, passed, failed,
                    judged == 0 ? 0.0 : (double) passed / judged);
        }
    }
}
