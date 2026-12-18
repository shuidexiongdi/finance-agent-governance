package com.bank.qc;

import com.bank.qc.engine.QcRuleCatalog;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.engine.ResponseClassifier;
import com.bank.qc.pipeline.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 1：可观测性探针 / 双轨对照 / 独立标注回归集。 */
class PipelineDiagnosticsTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final CaseBundleLoader loader = new CaseBundleLoader(mapper);
    private final TranscriptNormalizer normalizer = new TranscriptNormalizer();
    private final CaseBindingGate gate = new CaseBindingGate();
    private final QcRuleCatalog catalog = new QcRuleCatalog(mapper);
    private final ResponseClassifier classifier = new ResponseClassifier(mapper);
    private final QcRuleEngine engine = new QcRuleEngine(catalog, classifier);
    private final EngineInspector inspector =
            new EngineInspector(engine, catalog, classifier, normalizer, gate, loader);
    private final DiffAttributor attributor = new DiffAttributor();

    private static String real() throws Exception {
        return Files.readString(Path.of("src/test/resources/transcripts/real_callback.txt"));
    }

    @Test
    void diagnosticsExposeParsingClassificationAnchorsCleaningAndBinding() throws Exception {
        Diagnostics d = inspector.inspect(real());
        Map<String, Object> p = d.getParsing();
        assertEquals(37, p.get("totalLines"), "36 行原文 + 末尾换行");
        assertTrue((Integer) p.get("turns") >= 30, "规范化后仅显式角色行构成轮次");
        assertEquals(3, p.get("metaLines"), "标题+两条括号元信息被过滤");
        assertTrue(d.getClassifications().size() >= 15, "客户应答分类逐条可见");
        assertFalse(d.getAnchorHits().isEmpty(), "锚点命中位置可回放");
        assertTrue(d.getAnchorHits().stream().noneMatch(h -> (Integer) h.get("lineNo") <= 3),
                "元信息行不应再触发锚点");
        assertTrue(d.getCleaningComparison().containsKey("rawVerdict"));
        assertTrue(d.getCleaningComparison().containsKey("classificationChangedByCleaning"));
        assertEquals(false, d.getBinding().get("accepted"));
        assertTrue(d.getGapNotes().stream().anyMatch(s -> s.contains("数据缺口")));
        assertTrue(d.getGapNotes().stream().anyMatch(s -> s.contains("口径冲突")));
        assertTrue(d.snapshot().containsKey("diffs"));
    }

    @Test
    void diffAttributorAttributesToLayersAndSuggestsRegressionCases() throws Exception {
        Diagnostics d = inspector.inspect(real());
        List<Diagnostics.Diff> diffs = attributor.attribute(d, "MANUAL_REVIEW", "PASS",
                List.of("R10", "R05"), List.of("R12"));
        assertTrue(diffs.stream().anyMatch(x -> x.layer().equals(DiffAttributor.LAYER_ARCHITECTURE)));
        assertTrue(diffs.stream().anyMatch(x -> x.ruleId().equals("R10")));
        assertTrue(diffs.stream().anyMatch(x -> x.suggestedCaseId().equals("diag-fn-R12")));
        assertTrue(diffs.stream().anyMatch(x -> x.layer().equals(DiffAttributor.LAYER_DATA)
                && x.ruleId().equals("case-binding")));
        assertTrue(d.getSuggestedCases().contains("diag-fp-R10"));
    }

    @Test
    void regressionCasesAreIndependentlyLabeledNotEngineDerived() throws Exception {
        String real = real();
        Diagnostics d = inspector.inspect(real);
        attributor.attribute(d, "MANUAL_REVIEW", "PASS", List.of("R10"), List.of("R12"));
        var generator = new RegressionCaseGenerator(new com.bank.agent.governance.eval.EvalArtifactStore() {
            @Override public void saveSet(com.bank.agent.governance.eval.EvalSet set) {}
            @Override public java.util.Optional<com.bank.agent.governance.eval.EvalSet> findSet(String n, String v) { return java.util.Optional.empty(); }
            @Override public java.util.List<com.bank.agent.governance.eval.EvalSet> listSets() { return List.of(); }
            @Override public void saveReport(com.bank.agent.governance.eval.EvalReport r) {}
            @Override public java.util.Optional<com.bank.agent.governance.eval.EvalReport> findReport(String id) { return java.util.Optional.empty(); }
            @Override public java.util.List<com.bank.agent.governance.eval.EvalReport> listReports() { return List.of(); }
            @Override public void saveGateResult(com.bank.agent.governance.eval.GateResult r) {}
            @Override public java.util.List<com.bank.agent.governance.eval.GateResult> listGateResults() { return List.of(); }
        });
        var labeled = generator.labeledCases(real);
        assertEquals(5, labeled.size());
        assertTrue(labeled.stream().allMatch(c -> "DIAGNOSIS_LABELED".equals(c.source())));
        assertTrue(labeled.stream().allMatch(c -> c.approved()));
        assertTrue(labeled.stream().allMatch(c -> c.metadata().containsKey("labelBasis")));
        var generated = generator.fromDiffs(d, real, "PASS");
        assertFalse(generated.isEmpty());
        assertTrue(generated.stream().allMatch(c -> "PASS".equals(c.expectedVerdict())),
                "生成用例标签取独立基准，不取引擎输出");
        var set = generator.generate("v1", d, real, "PASS");
        assertNotNull(set.getFingerprint());
        assertTrue(set.getCases().size() >= 6);
    }
}
