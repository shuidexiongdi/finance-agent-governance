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
 * 批量评测执行器：按评测集逐条调用真实执行管线，按指定判定器打分，产出可对比的报告。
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

    /**
     * 跑批。version 为候选/基线标签（如 v1、v2-bad-rule），便于门禁做版本对比。
     */
    public EvalReport run(EvalSet set, String version, String judgerName) {
        Judger judger = judgers.get(judgerName == null ? "rule" : judgerName);
        if (judger == null) {
            throw new IllegalArgumentException("未知判定器: " + judgerName + " 可用=" + judgers.keySet());
        }
        EvalCaseExecutor executor = executorProvider.getIfAvailable();
        if (executor == null) {
            throw new IllegalStateException("未装配 EvalCaseExecutor，评测跑批需要业务侧提供执行器");
        }
        long start = System.currentTimeMillis();
        List<EvalCaseResult> results = new ArrayList<>();
        for (EvalCase c : set.enabledCases()) {
            EvalObservation observation;
            long caseStart = System.currentTimeMillis();
            try {
                observation = executor.execute(c);
            } catch (Exception e) {
                log.warn("评测用例执行失败 case={} error={}", c.id(), e.toString());
                observation = new EvalObservation("ERROR", "评测执行异常: " + e.getMessage(),
                        RiskLevel.HIGH, null, false, true, e.getMessage(), false, null,
                        null, System.currentTimeMillis() - caseStart, 0.0, null,
                        List.of(), Map.of(), e.toString());
            }
            Judgement judgement = judger.judge(c, observation);
            results.add(new EvalCaseResult(c, observation, judgement));
            recordSample(set, c, observation, judgement);
        }
        EvalMetrics metrics = compute(results);
        EvalReport report = new EvalReport(
                "eval-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                set.getName(), set.getVersion(), version, judger.name(), set.getScenario(),
                Instant.now(), metrics, results);
        log.info("评测跑批完成 report={} set={}/{} judger={} total={} accuracy={} p95={}ms cost={}ms",
                report.getId(), set.getName(), set.getVersion(), judger.name(),
                metrics.total(), String.format("%.3f", metrics.accuracy()),
                metrics.p95LatencyMs(), System.currentTimeMillis() - start);
        return report;
    }

    private void recordSample(EvalSet set, EvalCase c, EvalObservation o, Judgement j) {
        EvalHook hook = evalHookProvider == null ? null : evalHookProvider.getIfAvailable();
        if (hook == null) return;
        try {
            // 租户/意图取真实执行观测，避免落库出现 tenant_id/intent_id 为 null 的脏样本。
            // 观测由执行器从 InvocationContext/AgentContext 填充，Runner 不自行猜测。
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
                    || "FAIL".equalsIgnoreCase(c.expectedVerdict());
            boolean actualReject = o.complianceReject() || "FAIL".equalsIgnoreCase(o.verdict());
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
}
