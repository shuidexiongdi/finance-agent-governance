package com.bank.qc;

import com.bank.qc.engine.*;
import com.bank.qc.pipeline.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 诊断模式：任意文本可质检，但未绑定案例时绝不冒充 PASS。 */
class DiagnosticModeTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final CaseBundleLoader loader = new CaseBundleLoader(mapper);
    private final TranscriptNormalizer normalizer = new TranscriptNormalizer();
    private final CaseBindingGate gate = new CaseBindingGate();
    private final CaseBundleRegistry registry = new CaseBundleRegistry(mapper, loader);
    private final QcRuleCatalog catalog = new QcRuleCatalog(mapper);
    private final ResponseClassifier classifier = new ResponseClassifier(mapper);
    private final QcRuleEngine engine = new QcRuleEngine(catalog, classifier);
    private final QuestionUnitBuilder units = new QuestionUnitBuilder(
            new QuestionTemplateRenderer(), new QuestionAligner(), classifier, loader);
    private final EngineInspector inspector =
            new EngineInspector(engine, catalog, classifier, normalizer, gate, loader);
    private final DiffAttributor attributor = new DiffAttributor();
    private final RuleJudgeMetadata metadata = new RuleJudgeMetadata(mapper);
    private final PipelineEvalGate evalGate = new PipelineEvalGate();

    private final QcPipeline pipeline = new QcPipeline(normalizer, gate, loader, units, engine,
            new L4bSystemDataChecker(loader, metadata), new RuleBasedSemanticAligner(),
            inspector, attributor, evalGate, metadata, registry);

    private String real() {
        try (var in = getClass().getResourceAsStream("/transcripts/real_callback.txt")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void strictStillFailClosed() {
        QcPipeline.PipelineOutcome out = pipeline.run(real(), null, null, null, "STRICT", null);
        assertEquals("CASE_MISMATCH", out.verdict());
        assertFalse(out.judged());
    }

    @Test
    void diagnosticRunsRedlineOnlyAndNeverPasses() {
        QcPipeline.PipelineOutcome clean = pipeline.run(real(), null, null, null, "DIAGNOSTIC", null);
        assertEquals("MANUAL_REVIEW", clean.verdict(), "无红线也不得 PASS");
        assertEquals("MEDIUM", clean.riskLevel());
        assertEquals(0, clean.deduction());
        assertTrue(clean.judged());
        assertTrue(clean.violations().isEmpty());
        assertEquals(25, clean.manualItems().size(), "其余 25 条转人工");
        assertTrue(clean.reason().contains("非合规结论"));
        assertEquals("DIAGNOSTIC_ONLY", clean.semanticAligner());
    }

    @Test
    void diagnosticStillCatchesDeterministicRedline() {
        String violating = real() + "\n坐席：退还给您的现金价值大于您所交的保费。\n";
        QcPipeline.PipelineOutcome out = pipeline.run(violating, null, null, null, "DIAGNOSTIC", null);
        assertEquals("FAIL", out.verdict(), "确定性红线与案例绑定无关，照常判定");
        assertTrue(out.violations().stream().anyMatch(v -> v.ruleId().equals("R23")));
        assertTrue(out.deduction() >= 30);
        assertTrue(out.violations().stream().allMatch(v -> !v.lineNos().isEmpty()), "证据必须带行号");
    }

    @Test
    void registryHasAtLeastOneCase() {
        assertTrue(registry.size() >= 1);
        assertNotNull(registry.catalog());
        assertFalse(registry.catalog().isEmpty());
    }
}
