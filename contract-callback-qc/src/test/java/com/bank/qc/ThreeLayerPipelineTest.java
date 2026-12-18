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

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 3：三层判定责任矩阵、语义证据契约、规则级门禁与管线编排。 */
class ThreeLayerPipelineTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final CaseBundleLoader loader = new CaseBundleLoader(mapper);
    private final TranscriptNormalizer normalizer = new TranscriptNormalizer();
    private final CaseBindingGate bindingGate = new CaseBindingGate();
    private final QcRuleCatalog catalog = new QcRuleCatalog(mapper);
    private final ResponseClassifier classifier = new ResponseClassifier(mapper);
    private final QcRuleEngine engine = new QcRuleEngine(catalog, classifier);
    private final QuestionTemplateRenderer renderer = new QuestionTemplateRenderer();
    private final QuestionAligner aligner = new QuestionAligner();
    private final QuestionUnitBuilder unitBuilder =
            new QuestionUnitBuilder(renderer, aligner, classifier, loader);
    private final RuleJudgeMetadata metadata = new RuleJudgeMetadata(mapper);
    private final L4bSystemDataChecker l4b = new L4bSystemDataChecker(loader, metadata);
    private final SemanticAligner l4c = new RuleBasedSemanticAligner();
    private final EngineInspector inspector =
            new EngineInspector(engine, catalog, classifier, normalizer, bindingGate, loader);
    private final DiffAttributor attributor = new DiffAttributor();
    private final PipelineEvalGate gate = new PipelineEvalGate();
    private final QcPipeline pipeline = new QcPipeline(normalizer, bindingGate, loader,
            unitBuilder, engine, l4b, l4c, inspector, attributor, gate, metadata);

    private static final String SAME_CASE = """
            前海盛世财富终身寿险（万能型） — 客户回访语音文本
            （客户：1680790客户女士 ｜ 回访工号：*** ｜ 投保日期：2015-04-15）

            坐席：（0分1秒）您好，请问您是1680790客户女士吗？
            客户：是。
            坐席：（0分6秒）您购买的前海盛世财富终身寿险（万能型），保险期间是终身，是一次性缴费的，缴费金额是20000.00元，请问您是否了解？
            客户：嗯，是吧。
            坐席：（0分20秒）请问这份产品的保险责任和责任免除，也就是保什么，不保什么，您是否了解？
            客户：嗯，知道一部分。
            坐席：需要得到您明确答复，再确认一下。
            客户：知道。
            """;

    @Test
    void judgeMetadataCoversAllRulesWithResponsibilityMatrix() {
        assertEquals(25, metadata.all().size());
        assertEquals(8, metadata.byLayer("L4a").size());
        assertEquals(10, metadata.byLayer("L4b").size());
        assertEquals(6, metadata.byLayer("L4c").size());
        assertEquals(1, metadata.byLayer("MANUAL").size());
        assertEquals(6, metadata.all().stream().filter(e -> e.llmAllowed).count());
        assertFalse(metadata.get("R01").llmAllowed);
        assertTrue(metadata.get("R20").llmAllowed);
        assertFalse(metadata.get("R03").llmAllowed);
        assertEquals("SYSTEM_DATA", metadata.get("R25").judgeMode);
    }

    @Test
    void l4bUsesAuthoritativeValuesAndRegistersGapsAsManualOnly() {
        var n = normalizer.normalize(SAME_CASE);
        var units = unitBuilder.build(n, null);
        var ev = l4b.check(n, units);
        assertTrue(l4b.hasAuthority(loader.get(), "险种名称"), "险种名称有非脱敏权威值");
        assertFalse(ev.stream().filter(e -> e.ruleId().equals("R16")).anyMatch(VerdictEvidence::violation),
                "同案例险种名称一致，不得误伤");
        assertFalse(ev.stream().filter(e -> e.ruleId().equals("R22")).anyMatch(VerdictEvidence::violation));
        assertTrue(ev.stream().anyMatch(e -> e.ruleId().equals("R12") && !e.actionable()),
                "问卷勾选答案缺失只能转人工");
        assertTrue(ev.stream().anyMatch(e -> e.ruleId().equals("R03") && !e.actionable()),
                "换证编码缺口转人工");
        assertTrue(ev.stream().filter(VerdictEvidence::violation).allMatch(VerdictEvidence::verifiable));
        assertTrue(ev.stream().filter(e -> e.layer().equals(VerdictEvidence.LAYER_L4B))
                .allMatch(e -> e.judgeMode().equals(VerdictEvidence.MODE_SYSTEM_DATA)));
    }

    @Test
    void semanticAlignerHandlesColloquialVariantsAndAlwaysCitesLineNumbers() {
        assertEquals("CLEAR", RuleBasedSemanticAligner.classify("嗯，是吧"));
        assertEquals("VAGUE", RuleBasedSemanticAligner.classify("嗯，知道一部分"));
        assertEquals("NEGATIVE", RuleBasedSemanticAligner.classify("不接受"));
        assertEquals("NEGATIVE", RuleBasedSemanticAligner.classify("没有"));
        var n = normalizer.normalize(SAME_CASE);
        var ev = l4c.align(n, unitBuilder.build(n, null));
        assertFalse(ev.isEmpty());
        assertTrue(ev.stream().allMatch(e -> e.lineNos() != null && !e.lineNos().isEmpty()));
        assertTrue(ev.stream().allMatch(e -> e.layer().equals(VerdictEvidence.LAYER_L4C)));
        assertTrue(ev.stream().allMatch(e -> e.judgeMode().equals(VerdictEvidence.MODE_LLM_SEMANTIC)));
        assertTrue(ev.stream().allMatch(VerdictEvidence::verifiable));
        assertTrue(ev.stream().anyMatch(e -> e.ruleId().equals("R18")), "含糊应答应进入语义判定");
        assertEquals("OFFLINE_LEXICON", l4c.name());
        assertFalse(l4c.llmBacked());
    }

    @Test
    void pipelineRejectsRealTranscriptFailClosed() throws Exception {
        String real = Files.readString(Path.of("src/test/resources/transcripts/real_callback.txt"));
        var outcome = pipeline.run(real, null, "PASS", List.of());
        assertEquals("CASE_MISMATCH", outcome.verdict());
        assertFalse(outcome.judged());
        assertEquals(0, outcome.deduction());
        assertTrue(outcome.allEvidence().isEmpty(), "绑定失败不得运行任何判定层");
        assertFalse(outcome.diagnostics().getParsing().isEmpty());
    }

    @Test
    void pipelineSeparatesManualItemsFromSatisfiedRulesAndDeduplicates() {
        var ok = pipeline.run(SAME_CASE, null, "MANUAL_REVIEW", List.of());
        assertTrue(ok.judged());
        assertEquals("MANUAL_REVIEW", ok.verdict(), ok.reason());
        assertTrue(ok.violations().isEmpty());
        assertFalse(ok.manualItems().isEmpty(), "数据缺口单列，不混入满足规则");
        assertTrue(ok.gateResult().passed(), "L4c 证据必须带行号: " + ok.gateResult().violations());
        assertEquals("OFFLINE_LEXICON", ok.semanticAligner());
        assertFalse(ok.llmBacked());
        assertTrue(ok.snapshot().containsKey("diagnostics"));

        String bad = SAME_CASE + "坐席：退还给您的现金价值大于您所交的保费。\n客户：好的。\n";
        var fail = pipeline.run(bad, null, "FAIL", List.of("R23"));
        assertEquals("FAIL", fail.verdict(), fail.reason());
        assertEquals(30, fail.deduction(), "R23 与禁用话术同族只计一次违规事实");
        assertTrue(fail.violations().stream().anyMatch(e -> e.ruleId().equals("R23")));
        assertTrue(fail.gateResult().precision() >= 0.5);
    }

    @Test
    void gateRejectsUnverifiableSemanticEvidence() {
        VerdictEvidence fake = new VerdictEvidence("R20", VerdictEvidence.MODE_LLM_SEMANTIC,
                VerdictEvidence.LAYER_L4C, "无行号幻觉输出", List.of(), null, null,
                true, true, "伪造");
        var g = gate.evaluate(List.of(fake), List.of("R20"), "TEST");
        assertFalse(g.passed());
        assertTrue(g.violations().stream().anyMatch(v -> v.contains("缺原始行号")));
    }
}
