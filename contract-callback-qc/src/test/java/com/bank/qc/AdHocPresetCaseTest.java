package com.bank.qc;

import com.bank.qc.engine.*;
import com.bank.qc.pipeline.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 原始案例预设 + 结构化 JSON 入参验证。 */
class AdHocPresetCaseTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AdHocPresetService presets = new AdHocPresetService(mapper);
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
    private final QcPipeline pipeline = new QcPipeline(normalizer, gate, loader, units, engine,
            l4b, new RuleBasedSemanticAligner(), inspector, attributor, evalGate, metadata, registry);

    @SuppressWarnings("unchecked")
    private AdHocCaseInput inputOf(String presetId) {
        Map<String, Object> full = presets.get(presetId);
        return mapper.convertValue(full.get("caseData"), AdHocCaseInput.class);
    }

    @Test
    void threeOriginalPresetsAreLoadable() {
        assertEquals(3, presets.list().size());
        assertEquals(List.of("ORIGINAL-2015", "ORIGINAL-2026-YINAIHUA", "ORIGINAL-MIXED-DEMO"),
                presets.list().stream().map(p -> p.get("id")).toList());
        assertThrows(IllegalArgumentException.class, () -> presets.get("NOT-EXIST"));
    }

    @Test
    void original2015PresetCarriesPolicyScriptAndCheckedResults() {
        Map<String, Object> full = presets.get("ORIGINAL-2015");
        assertEquals("", full.get("transcript"), "原始 2015 材料没有同案例录音，不得臆造");
        AdHocCaseBundleFactory.AdHocBundle built = factory.build(inputOf("ORIGINAL-2015"));
        CaseBundle b = built.bundle();
        assertEquals(13, b.standardQuestions.size());
        assertEquals(31, b.policyData.size(), "必须保留 Excel 全部 31 个原字段");
        assertTrue(b.policyData.containsKey("序号"));
        assertTrue(b.policyData.containsKey("缴费年限或年龄"));
        assertTrue(b.policyData.containsKey("保障年限或年龄"));
        assertEquals("20000", b.policyData.get("保费"));
        assertFalse(b.policyData.containsKey("险种保费"), "不得把原字段「保费」改写成「险种保费」");
        assertEquals("前海盛世财富终身寿险（万能型）", b.systemValue("险种名称"));
        assertEquals("2015-04-15", b.systemValue("回执签收日"));
        assertEquals("是（已勾选）", b.standardQuestions.get(7).checked, "第8题应保留原始勾选");
        assertEquals("是（已勾选）", b.standardQuestions.get(8).checked, "第9题应保留原始勾选");
        assertEquals("未勾选", b.standardQuestions.get(0).checked);
        assertTrue(b.qualityConflicts.stream().anyMatch(c -> "MANUAL_CONFIRM".equals(c.resolution)));
        assertTrue(built.warnings().isEmpty(), built.warnings().toString());

        @SuppressWarnings("unchecked")
        Map<String, Object> cd = (Map<String, Object>) full.get("caseData");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sheets = (List<Map<String, Object>>) cd.get("policySheets");
        assertEquals(3, sheets.size(), "应保留三张原始长表");
        assertEquals(List.of("分类", "字段", "值"), sheets.get(0).get("columns"));
        assertEquals(List.of("字段", "值"), sheets.get(1).get("columns"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> scriptSheets = (List<Map<String, Object>>) cd.get("scriptSheets");
        assertEquals(List.of("题号", "题目名称", "异常答案标记", "标准话术（逐字）", "选项", "截图勾选状态", "截图来源"),
                scriptSheets.get(0).get("columns"));
        @SuppressWarnings("unchecked")
        Map<String, Object> sourceRow = (Map<String, Object>)
                ((List<Map<String, Object>>) cd.get("standardQuestions")).get(1).get("sourceRow");
        assertEquals("是", sourceRow.get("异常答案标记"), "异常答案标记应保留原值「是」而非布尔值");
        assertEquals("16.13.43", sourceRow.get("截图来源"));
    }

    @Test
    void original2026PresetIsJudgeableAndDoesNotInventSystemFields() {
        Map<String, Object> full = presets.get("ORIGINAL-2026-YINAIHUA");
        assertTrue(((String) full.get("transcript")).contains("尹爱华"));
        AdHocCaseBundleFactory.AdHocBundle built = factory.build(inputOf("ORIGINAL-2026-YINAIHUA"));
        CaseBundle b = built.bundle();
        assertEquals(13, b.standardQuestions.size());
        assertEquals(6, b.policyData.size(), "仅使用录音中可观测的 6 个字段");
        assertNull(b.policyData.get("首期总保费"), "不得臆造保费");
        assertNull(b.policyData.get("回执签收日"), "不得臆造回执签收日");
        assertEquals("691", b.bindingKeys.get("agentNo"));

        QcPipeline.PipelineOutcome out = pipeline.run((String) full.get("transcript"), null, null, null,
                QcPipeline.RunOptions.withBundle(b, "STRICT", "ENFORCE"));
        assertTrue(out.judged(), out.reason());
        assertEquals(BindingResult.ACCEPT, out.binding().decision(), out.binding().reason());
        assertTrue(out.binding().verified());
        assertEquals("COMPLIANCE", new StandardQcResultAssembler(metadata)
                .assemble(out, b, built.warnings()).get("resultGrade"));
    }

    @Test
    void mixedOriginalInputsAreFailClosed() {
        Map<String, Object> full = presets.get("ORIGINAL-MIXED-DEMO");
        AdHocCaseBundleFactory.AdHocBundle built = factory.build(inputOf("ORIGINAL-MIXED-DEMO"));
        QcPipeline.PipelineOutcome out = pipeline.run((String) full.get("transcript"), null, null, null,
                QcPipeline.RunOptions.withBundle(built.bundle(), "STRICT", "ENFORCE"));
        assertEquals("CASE_MISMATCH", out.verdict());
        assertFalse(out.judged(), "错配案例禁止判定");
        assertFalse(out.binding().accepted());
    }

    @Test
    void structuredJsonAcceptsScalarNumbersAndCheckedResults() throws Exception {
        String json = """
                {"caseId":"JSON-001",
                 "policyData":{"险种名称":"测试产品","投保人年龄":59,"有效":true},
                 "standardQuestions":[{"no":1,"name":"确认本人","script":"您好，请问是您本人吗？","checked":"未勾选"},
                                      {"no":2,"name":"确认投保","script":"感谢您投保测试产品","checked":"未勾选"}],
                 "checkedResults":{"第2题":"是（已勾选）"}}
                """;
        AdHocCaseInput in = mapper.readValue(json, AdHocCaseInput.class);
        AdHocCaseBundleFactory.AdHocBundle built = factory.build(in);
        assertEquals("59", built.bundle().policyData.get("投保人年龄"), "JSON 数字标量应转字符串");
        assertEquals("true", built.bundle().policyData.get("有效"), "JSON 布尔标量应转字符串");
        assertEquals("未勾选", built.bundle().standardQuestions.get(0).checked);
        assertEquals("是（已勾选）", built.bundle().standardQuestions.get(1).checked,
                "独立勾选结果应覆盖话术内的 checked");
        assertTrue(built.warnings().isEmpty(), built.warnings().toString());
    }
}
