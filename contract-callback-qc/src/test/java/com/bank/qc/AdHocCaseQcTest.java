package com.bank.qc;

import com.bank.qc.engine.*;
import com.bank.qc.pipeline.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 自建案例质检 + P0 修复（bundle 透传）验证。
 *
 * <p>核心断言：L3 题目对齐与 L4b 系统数据核对必须使用调用方传入的案例包，
 * 而不是内置 loader 的案例包；否则「绑定通过但用另一单数据判定」会静默出错。</p>
 */
class AdHocCaseQcTest {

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
    private final L4bSystemDataChecker l4b = new L4bSystemDataChecker(loader, metadata);
    private final AdHocCaseBundleFactory factory = new AdHocCaseBundleFactory(metadata);
    private final StandardQcResultAssembler assembler = new StandardQcResultAssembler(metadata);

    private final QcPipeline pipeline = new QcPipeline(normalizer, gate, loader, units, engine,
            l4b, new RuleBasedSemanticAligner(), inspector, attributor, evalGate, metadata, registry);

    private String real() {
        try (var in = getClass().getResourceAsStream("/transcripts/real_callback.txt")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private AdHocCaseInput input() {
        return new AdHocCaseInput(
                "ADHOC-TEST-001", "adhoc-1",
                String.join("\n",
                        "客户标识：尹爱华女士",
                        "投保日期：2026年10月31日",
                        "险种名称：前海智慧优选2026A养老年金保险分红型",
                        "回访工号：691",
                        "销售人员姓名：黄新武",
                        "客服热线：956099",
                        "保障期间（主险）：终身",
                        "首期总保费：20000.00元",
                        "回执签收日：2026-11-05",
                        "投保人证件号码：11010119681121****"),
                null,
                String.join("\n",
                        "1｜确认本人｜您好，请问您是尹爱华女士吗？",
                        "2｜确认投保信息｜尹爱华女士您好，我是前海人寿保险公司的服务人员，工号691，感谢您于2026年的10月31日通过代理人购买了我公司的前海智慧优选2026A养老年金保险分红型。",
                        "3｜身份核对｜为确保是客户本人接受回访，我们需要核对您的身份信息，请问您的出生年月日是一九多少年几月几号？",
                        "8｜缴费与保险期间｜请问交费频率、交费金额、交费期间、保障期间您知道吗？",
                        "9｜保险责任与免责｜请问这份产品的保险责任和责任免除，也就是保什么不保什么，您知道吗？"),
                null, null, null, null, null, null);
    }

    @Test
    void factoryParsesTableTextAndDerivesBindingKeys() {
        AdHocCaseBundleFactory.AdHocBundle built = factory.build(input());
        CaseBundle b = built.bundle();
        assertEquals("ADHOC-TEST-001", b.caseId);
        assertEquals(5, b.standardQuestions.size());
        assertEquals("确认本人", b.standardQuestions.get(0).name);
        assertEquals("尹爱华女士", b.bindingKeys.get("customerMarker"));
        assertEquals("691", b.bindingKeys.get("agentNo"));
        assertEquals("前海智慧优选2026A养老年金保险分红型", b.bindingKeys.get("productName"));
        assertEquals("2026年10月31日", b.bindingKeys.get("applicationDate"));
        assertTrue(b.templateValues.containsKey("coveragePeriod"));
        assertTrue(b.maskWhitelist.contains("11010119681121****"), "脱敏值必须进白名单");
        assertTrue(b.dataGaps.stream().anyMatch(g -> g.contains("R01")), "缺失权威字段登记为缺口");
        assertTrue(built.warnings().isEmpty(), "规范输入不应产生解析告警: " + built.warnings());
    }

    @Test
    void factoryRejectsEmptyInput() {
        assertThrows(IllegalArgumentException.class,
                () -> factory.build(new AdHocCaseInput(null, null, "", null, "", null,
                        null, null, null, null, null)));
        assertThrows(IllegalArgumentException.class,
                () -> factory.build(new AdHocCaseInput(null, null, "险种名称：X", null, "", null,
                        null, null, null, null, null)));
    }

    @Test
    void factoryWarnsOnUnparsableLines() {
        AdHocCaseInput in = new AdHocCaseInput(null, null,
                "险种名称：前海智慧优选2026A养老年金保险分红型\n这一行没有分隔符",
                null, "1｜确认本人｜您好，请问您是尹爱华女士吗？\n没有题号的话术行", null,
                null, null, null, null, null);
        AdHocCaseBundleFactory.AdHocBundle built = factory.build(in);
        assertEquals(2, built.warnings().size(), built.warnings().toString());
        assertTrue(built.bundle().caseId.startsWith("ADHOC-"));
    }

    /** P0：L4b 必须使用传入的案例包，而不是内置 loader。 */
    @Test
    void l4bUsesProvidedBundleNotBuiltin() {
        CaseBundle adhoc = factory.build(input()).bundle();
        NormalizedTranscript n = normalizer.normalize(real());
        List<QuestionUnit> us = units.build(n, null, adhoc);

        List<VerdictEvidence> withAdhoc = l4b.check(n, us, adhoc);
        List<VerdictEvidence> withBuiltin = l4b.check(n, us);

        String adhocProduct = adhoc.systemValue("险种名称");
        String builtinProduct = loader.get().systemValue("险种名称");
        assertNotEquals(adhocProduct, builtinProduct);

        // 内置案例包（另一单）会因产品名不一致产生 R16/R22 违规；自建案例包不应产生。
        assertTrue(withBuiltin.stream().anyMatch(e -> e.violation()
                        && (e.ruleId().equals("R16") || e.ruleId().equals("R22"))),
                "内置案例包与本录音产品名不同，应命中产品名不一致");
        assertTrue(withAdhoc.stream().noneMatch(e -> e.violation()
                        && (e.ruleId().equals("R16") || e.ruleId().equals("R22"))),
                "自建案例包产品名一致，不应命中");
    }

    /** P0：题目对齐基准必须来自传入的案例包。 */
    @Test
    void questionUnitsUseProvidedBundle() {
        CaseBundle adhoc = factory.build(input()).bundle();
        NormalizedTranscript n = normalizer.normalize(real());
        List<QuestionUnit> us = units.build(n, null, adhoc);
        QuestionUnit q1 = us.stream().filter(u -> u.getNo() == 1).findFirst().orElseThrow();
        assertTrue(q1.getStandardScript().contains("尹爱华女士"),
                "题 1 标准话术应来自自建案例: " + q1.getStandardScript());
        assertTrue(us.stream().noneMatch(u -> u.getNo() == 13),
                "自建案例只给了 5 题，不应出现内置案例的第 13 题");
    }

    @Test
    void adhocRunIsJudgedWithVerifiedBinding() {
        CaseBundle adhoc = factory.build(input()).bundle();
        QcPipeline.PipelineOutcome out = pipeline.run(real(), null, null, null,
                QcPipeline.RunOptions.withBundle(adhoc, "STRICT", "ENFORCE"));

        assertTrue(out.judged(), "自建案例应可判定: " + out.reason());
        assertEquals(BindingResult.ACCEPT, out.binding().decision(), out.binding().reason());
        assertTrue(out.binding().verified());
        assertEquals(adhoc.fingerprint(), out.bundleFingerprint(), "指纹必须来自本次案例包");

        Map<String, Object> std = assembler.assemble(out, adhoc, List.of());
        assertEquals(StandardQcResultAssembler.SCHEMA_VERSION, std.get("schemaVersion"));
        assertEquals("COMPLIANCE", std.get("resultGrade"));
        assertEquals("ADHOC-TEST-001", std.get("boundCaseId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ruleResults = (List<Map<String, Object>>) std.get("ruleResults");
        assertEquals(25, ruleResults.size(), "逐规则状态必须覆盖 25 条");
        assertTrue(ruleResults.stream().anyMatch(r -> "VIOLATION".equals(r.get("status"))
                || "MANUAL".equals(r.get("status")) || "PASSED".equals(r.get("status"))));
        @SuppressWarnings("unchecked")
        Map<String, Object> counts = (Map<String, Object>) std.get("counts");
        assertEquals(25, counts.get("rules"));
    }

    @Test
    void adhocRunCatchesRedlineWithAdhocBundle() {
        CaseBundle adhoc = factory.build(input()).bundle();
        String violating = real() + "\n坐席：退还给您的现金价值大于您所交的保费。\n";
        QcPipeline.PipelineOutcome out = pipeline.run(violating, null, null, null,
                QcPipeline.RunOptions.withBundle(adhoc, "STRICT", "ENFORCE"));
        assertEquals("FAIL", out.verdict());
        assertTrue(out.violations().stream().anyMatch(v -> v.ruleId().equals("R23")));
    }

    @Test
    void skipPolicyNeverGivesComplianceGrade() {
        CaseBundle adhoc = factory.build(input()).bundle();
        QcPipeline.PipelineOutcome out = pipeline.run(real(), null, null, null,
                QcPipeline.RunOptions.withBundle(adhoc, "STRICT", "SKIP"));
        assertEquals(BindingResult.CALLER_ASSERTED, out.binding().decision());
        assertFalse(out.binding().verified());
        assertNotEquals("PASS", out.verdict(), "绑定未校验时禁止 PASS");
        Map<String, Object> std = assembler.assemble(out, adhoc, List.of());
        assertEquals("NON_COMPLIANCE", std.get("resultGrade"));
        assertEquals("SKIP", std.get("bindingPolicy"));
    }

    @Test
    void lenientPolicyForbidsPassOnMismatch() {
        AdHocCaseInput wrong = new AdHocCaseInput("ADHOC-WRONG", null,
                "客户标识：张三先生\n回访工号：999\n险种名称：另一款保险",
                null, "1｜确认本人｜您好，请问您是张三先生吗？", null,
                null, null, null, null, null);
        CaseBundle adhoc = factory.build(wrong).bundle();
        QcPipeline.PipelineOutcome out = pipeline.run(real(), null, null, null,
                QcPipeline.RunOptions.withBundle(adhoc, "STRICT", "LENIENT"));
        assertTrue(out.judged(), "LENIENT 应继续判定");
        assertFalse(out.binding().accepted());
        assertNotEquals("PASS", out.verdict());
    }

    @Test
    void unknownCaseIdIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> pipeline.run(real(), null, null, null, "STRICT", "NOT-REGISTERED"));
    }
}
