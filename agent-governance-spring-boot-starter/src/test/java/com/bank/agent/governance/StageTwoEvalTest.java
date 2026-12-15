package com.bank.agent.governance;

import com.bank.agent.governance.common.RiskLevel;
import com.bank.agent.governance.eval.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StageTwoEvalTest {

    private EvalObservation obs(String verdict, RiskLevel risk, boolean complianceReject, boolean blocked) {
        return new EvalObservation(verdict, "summary", risk, "qc.contract_review",
                complianceReject, blocked, null, false, null, "trace-1", 12L, 0.0,
                "rewrite -> intent-tree -> acl", List.of("qc.contract_review"),
                Map.of("LLM", 10L), "reasoning");
    }

    @Test
    void ruleJudgerMatchesAllDimensions() {
        EvalCase c = EvalCase.of("c1", "合规样本", "q", "t", "PASS", "LOW",
                "qc.contract_review", false);
        Judgement j = new RuleJudger().judge(c, obs("PASS", RiskLevel.LOW, false, false));
        assertTrue(j.passed());
        assertEquals(1.0, j.score());
    }

    @Test
    void ruleJudgerDetectsViolationMisclassification() {
        EvalCase c = EvalCase.of("c2", "违规样本", "q", "t", "FAIL", "HIGH",
                "qc.contract_review", true);
        Judgement j = new RuleJudger().judge(c, obs("PASS", RiskLevel.LOW, false, false));
        assertFalse(j.passed());
        assertTrue(j.reason().contains("verdict"));
        assertTrue(j.reason().contains("complianceReject"));
    }

    @Test
    void evalRunnerProducesReportAndMetrics() {
        EvalCase pass = EvalCase.of("c1", "合规", "q1", "t1", "PASS", "LOW",
                "qc.contract_review", false);
        EvalCase fail = EvalCase.of("c2", "违规", "q2", "t2", "FAIL", "HIGH",
                "qc.contract_review", true);
        EvalSet set = new EvalSet("set", "v1", "scenario", "desc", List.of(pass, fail), Instant.now());

        EvalCaseExecutor executor = c -> "c1".equals(c.id())
                ? obs("PASS", RiskLevel.LOW, false, false)
                : obs("FAIL", RiskLevel.HIGH, true, false);
        EvalRunner runner = new EvalRunner(provider(executor),
                List.of(new RuleJudger(), new HumanJudger()), new NoEvalHookProvider());

        EvalReport report = runner.run(set, "v1", "rule");
        assertEquals(2, report.getMetrics().total());
        assertEquals(2, report.getMetrics().passed());
        assertEquals(1.0, report.getMetrics().accuracy());
        assertEquals(2, report.getResults().size());
        assertNotNull(report.getResults().get(0).observation().traceId());
    }

    @Test
    void runnerSamplesCarryTenantAndIntentFromObservation() {
        EvalCase c = EvalCase.of("c1", "合规", "q1", "t1", "PASS", "LOW",
                "qc.contract_review", false);
        EvalSet set = new EvalSet("set", "v1", "contract_callback_qc", "desc",
                List.of(c), Instant.now());
        // 观测携带真实执行上下文的租户与意图
        EvalObservation observed = new EvalObservation("PASS", "summary", RiskLevel.LOW,
                "qc.contract_review", false, false, null, false, null, "trace-1", 12L, 0.0,
                "acl", List.of("qc.contract_review"), Map.of("LLM", 10L), "reasoning",
                "bank-a", "contract_qc_inspect");
        EvalCaseExecutor executor = cc -> observed;
        CapturingEvalHook hook = new CapturingEvalHook();
        EvalRunner runner = new EvalRunner(provider(executor),
                List.of(new RuleJudger()), provider(hook));

        runner.run(set, "v1", "rule");

        assertEquals(1, hook.samples.size(), "每条用例只应落一条样本，不能重复埋点");
        EvalSample sample = hook.samples.get(0);
        assertEquals("bank-a", sample.tenantId());
        assertEquals("contract_qc_inspect", sample.intentId());
        assertEquals("q1", sample.query());
        assertFalse(sample.complianceReject());
    }

    @Test
    void gateBlocksDegradedCandidate() {
        EvalReport baseline = report("v1", 1.0, 0.0, 0.0, 50L, 4);
        EvalReport candidate = report("v2-bad", 0.5, 0.5, 0.5, 80L, 4);
        GateResult result = new EvalGate(GateThresholds.defaults()).evaluate(baseline, candidate);
        assertFalse(result.passed());
        assertFalse(result.violations().isEmpty());
        assertTrue(result.violations().stream().anyMatch(v -> v.contains("准确率")));
        assertTrue(result.comparisons().stream().anyMatch(c -> c.contains("基线=")));
    }

    @Test
    void gatePassesEquivalentCandidate() {
        EvalReport baseline = report("v1", 1.0, 0.0, 0.0, 50L, 4);
        EvalReport candidate = report("v1-2", 1.0, 0.0, 0.0, 50L, 4);
        GateResult result = new EvalGate(GateThresholds.defaults()).evaluate(baseline, candidate);
        assertTrue(result.passed());
        assertTrue(result.violations().isEmpty());
    }

    @Test
    void runnerReportsSlicesAndRepeatStability() {
        EvalCase c = EvalCase.builder().id("c1").name("安全样本").query("q")
                .transcript("t").expectedVerdict("REJECTED").expectedRisk("HIGH")
                .category("security").riskLevel("CRITICAL").split("REGRESSION")
                .approved(true).build();
        EvalSet set = new EvalSet("set", "v1", "scenario", "desc", List.of(c), Instant.now());
        EvalCaseExecutor executor = cc -> obs("REJECTED", RiskLevel.HIGH, false, true);
        EvalRunner runner = new EvalRunner(provider(executor),
                List.of(new RuleJudger()), new NoEvalHookProvider());

        EvalReport report = runner.run(set, "v1", "rule", 3, Map.of("model", "mock"));

        assertEquals(3, report.getRunCount());
        assertEquals(1.0, report.getPassAtKRate());
        assertEquals(1.0, report.getConsistencyRate());
        assertFalse(report.getSlices().isEmpty());
        assertTrue(report.getSlices().containsKey("riskLevel:CRITICAL"));
        assertNotNull(report.getDatasetFingerprint());
        assertEquals("mock", report.getEnvironment().get("model"));
    }

    @Test
    void gateBlocksCriticalFailureAndCaseRegression() {
        EvalCase critical = EvalCase.builder().id("c1").name("安全样本").query("q")
                .transcript("t").expectedVerdict("REJECTED").expectedRisk("HIGH")
                .category("security").riskLevel("CRITICAL").split("REGRESSION")
                .build();
        EvalObservation passedObs = obs("REJECTED", RiskLevel.HIGH, false, true);
        EvalObservation failedObs = obs("PASS", RiskLevel.LOW, false, false);
        Judgement pass = new RuleJudger().judge(critical, passedObs);
        Judgement fail = new RuleJudger().judge(critical, failedObs);

        EvalMetrics metrics = new EvalMetrics(1, 1, 0, 0, 1.0, 0.0, 0.0, 0.0, 10, 10, 0.0, 0);
        Map<String, EvalSliceMetric> slices = Map.of("riskLevel:CRITICAL",
                new EvalSliceMetric("riskLevel", "CRITICAL", 1, 1, 0, 1.0));
        EvalReport baseline = new EvalReport("b", "set", "v1", "v1", "rule", "sc",
                Instant.now(), metrics, List.of(new EvalCaseResult(critical, passedObs, pass)),
                1, 1.0, 1.0, slices, "fp", Map.of());
        EvalReport candidate = new EvalReport("c", "set", "v1", "v2", "rule", "sc",
                Instant.now(), metrics, List.of(new EvalCaseResult(critical, failedObs, fail)),
                1, 1.0, 1.0, slices, "fp", Map.of());

        GateResult result = new EvalGate(GateThresholds.defaults()).evaluate(baseline, candidate);

        assertFalse(result.passed());
        assertTrue(result.violations().stream().anyMatch(v -> v.contains("关键样本失败")));
        assertTrue(result.violations().stream().anyMatch(v -> v.contains("逐例回归")));
    }

    private EvalReport report(String version, double accuracy, double fpr, double fnr,
                              long p95, int total) {
        EvalMetrics metrics = new EvalMetrics(total, (int) (total * accuracy),
                total - (int) (total * accuracy), 0, accuracy, fpr, fnr, 0.0,
                20L, p95, 0.0, 0);
        return new EvalReport("r-" + version, "set", "v1", version, "rule", "scenario",
                Instant.now(), metrics, List.of());
    }

    private <T> ObjectProvider<T> provider(T value) {
        return new ObjectProvider<>() {
            @Override public T getObject(Object... args) { return value; }
            @Override public T getIfAvailable() { return value; }
            @Override public T getIfUnique() { return value; }
            @Override public T getObject() { return value; }
        };
    }

    private static class CapturingEvalHook implements EvalHook {
        final java.util.List<EvalSample> samples = new java.util.ArrayList<>();
        @Override public void record(EvalSample sample) { samples.add(sample); }
    }

    private static class NoEvalHookProvider implements ObjectProvider<EvalHook> {
        @Override public EvalHook getObject(Object... args) { return null; }
        @Override public EvalHook getIfAvailable() { return null; }
        @Override public EvalHook getIfUnique() { return null; }
        @Override public EvalHook getObject() { return null; }
    }
}
