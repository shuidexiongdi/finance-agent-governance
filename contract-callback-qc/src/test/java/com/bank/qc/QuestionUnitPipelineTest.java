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

/** 阶段 2：话术模板渲染 / 题目对齐 / QuestionUnit / L4a 门禁收缩。 */
class QuestionUnitPipelineTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final CaseBundleLoader loader = new CaseBundleLoader(mapper);
    private final TranscriptNormalizer normalizer = new TranscriptNormalizer();
    private final QuestionTemplateRenderer renderer = new QuestionTemplateRenderer();
    private final QuestionAligner aligner = new QuestionAligner();
    private final ResponseClassifier classifier = new ResponseClassifier(mapper);
    private final QcRuleCatalog catalog = new QcRuleCatalog(mapper);
    private final QcRuleEngine engine = new QcRuleEngine(catalog, classifier);
    private final QuestionUnitBuilder builder =
            new QuestionUnitBuilder(renderer, aligner, classifier, loader);

    private static String real() throws Exception {
        return Files.readString(Path.of("src/test/resources/transcripts/real_callback.txt"));
    }

    @Test
    void templateRendersCaseSpecificScriptVerbatim() {
        var r = renderer.render(loader.get());
        assertEquals(13, r.questions().size());
        assertTrue(r.missingPlaceholders().isEmpty(), "随单占位符必须可由 CaseBundle 渲染");
        assertTrue(r.questions().stream().allMatch(q -> q.matchesVerbatim()),
                "渲染结果必须还原材料逐字话术");
        assertTrue(r.byNo(2).script().contains("2015-04-15"));
        assertTrue(r.byNo(2).script().contains("中国农业银行"));
        assertTrue(r.byNo(2).script().contains("工号***"));
        assertTrue(r.byNo(8).script().contains("20000.00元"));
        assertTrue(r.byNo(13).script().contains("956099"));
        var dist = renderer.placeholderDistribution(loader.get());
        assertEquals(List.of(1, 2), dist.get("customerMarker"));
        assertTrue(dist.get("productName").contains(8));
        assertEquals(9, dist.size(), "9 个随单占位要素");
    }

    @Test
    void alignmentBuildsQuestionUnitsAndRegistersDifferenceQuestions() throws Exception {
        var n = normalizer.normalize(real());
        var rendered = renderer.render(loader.get());
        var alignments = aligner.align(n, rendered);
        assertTrue(alignments.size() >= 14, "坐席句逐句对齐");
        assertTrue(alignments.stream().filter(QuestionAligner.Alignment::accepted).count() >= 9,
                "2-gram 重叠应能对齐多数标准题");
        assertTrue(alignments.stream().anyMatch(a -> !a.accepted()), "应存在未对齐的差异题/追问");

        Diagnostics d = new Diagnostics();
        List<QuestionUnit> units = builder.build(n, d);
        assertTrue(units.size() >= 13);
        assertTrue(units.stream().anyMatch(QuestionUnit::isDifferenceQuestion),
                "本单多出的题/追问登记为差异题，不强行归入");
        assertTrue(units.stream().anyMatch(u -> u.aligned()), "至少一题有对齐置信度与坐席行号");
        assertTrue(units.stream().anyMatch(u -> !u.getResponses().isEmpty()), "题目级客户应答序列");
        assertTrue(units.stream().anyMatch(u -> !u.getActions().isEmpty()), "解释/再确认多轮链");
        assertFalse(d.getQuestionAlignment().isEmpty());
        assertTrue(d.getParsing().containsKey("placeholderDistribution"));
        assertTrue(units.stream().allMatch(u -> u.snapshot().containsKey("evidenceLines")));
    }

    @Test
    void l4aGateIsDeterministicDeduplicatedAndDoesNotHurtCompliantSpeech() {
        String compliant = "坐席：您的相关信息已核对，一定符合保障需求。\n客户：好的。\n"
                + "坐席：那我们先继续下一题，稍后再解释。\n客户：嗯。";
        var n = normalizer.normalize(compliant);
        var evidence = engine.gate(n, builder.build(n, null), engine.defaultSpec());
        assertTrue(evidence.isEmpty(), "R10 收窄后不得误伤合规确认话术: " + evidence);

        String violation = "坐席：这个产品的收益基本能保证，大概每年五个点，这点您都了解了吗？\n客户：嗯。\n"
                + "坐席：退还给您的现金价值大于您所交的保费，不会对保险有影响。\n客户：好的。";
        var nv = normalizer.normalize(violation);
        var ev = engine.gate(nv, builder.build(nv, null), engine.defaultSpec());
        assertTrue(ev.stream().anyMatch(e -> e.ruleId().equals("R09")));
        assertTrue(ev.stream().anyMatch(e -> e.ruleId().equals("R10")));
        assertTrue(ev.stream().anyMatch(e -> e.ruleId().equals("R23")));
        assertTrue(ev.stream().anyMatch(e -> e.ruleId().equals("R24")));
        assertFalse(ev.stream().anyMatch(e -> e.ruleId().equals("FORBIDDEN_PHRASE")),
                "R23/R24 与禁用话术同族不得双扣");
        assertEquals(ev.size(), ev.stream().map(e -> e.ruleId() + "@" + e.lineNos()).distinct().count(),
                "同一违规事实只记一次");
        assertTrue(ev.stream().allMatch(VerdictEvidence::verifiable));
        assertTrue(ev.stream().allMatch(e -> e.layer().equals(VerdictEvidence.LAYER_L4A)));
    }

    @Test
    void l4aGateRequiresSameTopicForR11() {
        String crossTopic = "坐席：保障期间是20年。\n客户：好的。\n坐席：收益是最高的配置。\n客户：嗯。";
        var n = normalizer.normalize(crossTopic);
        var ev = engine.gate(n, builder.build(n, null), engine.defaultSpec());
        assertFalse(ev.stream().anyMatch(e -> e.ruleId().equals("R11")), "跨话题不得误关联");
        String sameSentence = "坐席：这款产品保障期间是最长的选择。\n客户：好的。";
        var n2 = normalizer.normalize(sameSentence);
        assertTrue(engine.gate(n2, builder.build(n2, null), engine.defaultSpec())
                .stream().anyMatch(e -> e.ruleId().equals("R11")));
    }
}
