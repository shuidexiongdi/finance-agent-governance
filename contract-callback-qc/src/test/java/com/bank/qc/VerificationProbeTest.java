package com.bank.qc;

import com.bank.qc.engine.QcRuleCatalog;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.engine.ResponseClassifier;
import com.bank.qc.pipeline.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 识别过程工程化验证：缺陷识别探针 + 控制变量实验台 + 缺陷门禁 + 回归用例闭环。
 *
 * <p>核心断言：核实能检出当年人工识别出的缺陷类别；判定被门禁拒绝时仍产出核实报告；
 * 核实产物永不包含 verdict。</p>
 */
class VerificationProbeTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AdHocPresetService presets = new AdHocPresetService(mapper);
    private final CaseBundleLoader loader = new CaseBundleLoader(mapper);
    private final TranscriptNormalizer normalizer = new TranscriptNormalizer();
    private final CaseBindingGate gate = new CaseBindingGate();
    private final QcRuleCatalog catalog = new QcRuleCatalog(mapper);
    private final ResponseClassifier classifier = new ResponseClassifier(mapper);
    private final QcRuleEngine engine = new QcRuleEngine(catalog, classifier);
    private final QuestionTemplateRenderer renderer = new QuestionTemplateRenderer();
    private final QuestionAligner aligner = new QuestionAligner();
    private final QuestionUnitBuilder units = new QuestionUnitBuilder(renderer, aligner, classifier, loader);
    private final EngineInspector inspector =
            new EngineInspector(engine, catalog, classifier, normalizer, gate, loader);
    private final RuleJudgeMetadata metadata = new RuleJudgeMetadata(mapper);
    private final PipelineEvalGate evalGate = new PipelineEvalGate();
    private final AdHocCaseBundleFactory factory = new AdHocCaseBundleFactory(metadata);
    private final DefectDetectionProbe probe = new DefectDetectionProbe(
            normalizer, renderer, aligner, classifier, gate, metadata, inspector, units);
    private final ControlVariableLab lab = new ControlVariableLab(
            normalizer, renderer, aligner, classifier, gate);
    private final RegressionCaseGenerator regression = new RegressionCaseGenerator(null);

    private record Fixture(String transcript, CaseBundle bundle) {}

    @SuppressWarnings("unchecked")
    private Fixture fixture(String presetId) {
        Map<String, Object> full = presets.get(presetId);
        AdHocCaseInput input = mapper.convertValue(full.get("caseData"), AdHocCaseInput.class);
        return new Fixture(String.valueOf(full.get("transcript")), factory.build(input).bundle());
    }

    private static boolean hasCode(VerificationReport r, String code) {
        return r.findings().stream().anyMatch(f -> code.equals(f.code()));
    }

    @Test
    void identificationProcessIsEngineeredAndNeverProducesVerdict() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        VerificationReport report = probe.verify(fx.transcript(), fx.bundle());

        assertTrue(report.identificationComplete(), "识别过程必须固化满 6 步");
        assertEquals(6, report.trace().size());
        assertEquals(List.of("1", "2", "3", "4", "5", "6"),
                report.trace().stream().map(t -> String.valueOf(t.get("step"))).toList());

        Map<String, Object> snapshot = report.snapshot();
        assertFalse(snapshot.containsKey("verdict"), "核实报告不得产出质检结论");
        assertFalse(snapshot.containsKey("riskLevel"));
        assertEquals(VerificationReport.SCHEMA_VERSION, snapshot.get("schemaVersion"));
        assertEquals(fx.bundle().caseId, snapshot.get("caseId"));
        assertEquals("跟单标准话术 + 保单/客户信息（本案例包），非 LLM 推断",
                report.benchmark().get("authority"));
    }

    @Test
    void eachStepExposesHowItIdentifiesAndHowCorrectnessIsGuaranteed() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        VerificationReport report = probe.verify(fx.transcript(), fx.bundle());
        List<Map<String, Object>> steps = report.trace().subList(0, 6);
        for (Map<String, Object> step : steps) {
            assertFalse(String.valueOf(step.get("how")).isBlank(), "缺少 how：" + step);
            assertFalse(String.valueOf(step.get("guarantee")).isBlank(), "缺少 guarantee：" + step);
        }
        assertTrue(String.valueOf(steps.get(0).get("how")).contains("角色标记"));
        assertTrue(String.valueOf(steps.get(1).get("guarantee")).contains("独立复算"));
        assertTrue(String.valueOf(steps.get(2).get("how")).contains("只改一个输入维度"));
        assertTrue(String.valueOf(steps.get(3).get("guarantee")).contains("TEMPLATE_VERBATIM_MISMATCH"));
        assertTrue(String.valueOf(steps.get(4).get("guarantee")).contains("不由 LLM 补全"));
        assertTrue(String.valueOf(steps.get(5).get("guarantee")).contains("fail-closed"));
        assertTrue(String.valueOf(steps.get(5).get("guarantee")).contains("永不产出 verdict"));

        Map<String, Object> classes = probe.classes();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> catalog = (List<Map<String, Object>>) classes.get("steps");
        assertEquals(6, catalog.size());
        assertEquals(DefectDetectionProbe.STEP_SPECS.stream()
                        .map(DefectDetectionProbe.StepSpec::step).toList(),
                catalog.stream().map(s -> String.valueOf(s.get("step"))).toList());
        assertTrue(catalog.stream().allMatch(s -> !String.valueOf(s.get("how")).isBlank()
                && !String.valueOf(s.get("guarantee")).isBlank()));
    }

    @Test
    void recognitionProcessIsExplicitStepByStepAndFalsifiable() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        VerificationReport report = probe.verify(fx.transcript(), fx.bundle());
        probe.applyMutations(report, lab.run(fx.transcript(), fx.bundle()));

        assertTrue(report.recognitionExplicit(), "每步须自证齐全");
        assertTrue(report.recognitionSteps().size() >= 6);
        for (RecognitionStep s : report.recognitionSteps()) {
            assertTrue(s.selfContained(), "步骤要素缺失：" + s.step() + " " + s.name());
            assertEquals(RecognitionStep.LLM_ROLE_NONE, s.llmRole(),
                    "识别权威不得交给 LLM 推断：" + s.step());
            assertFalse(s.question().isBlank(), "必须写明这一步在回答什么：" + s.step());
            assertFalse(s.authority().isBlank(), "必须写明权威输入来自哪里：" + s.step());
            assertFalse(s.method().isBlank(), "必须写明用什么方法识别：" + s.step());
            assertFalse(s.guarantees().isEmpty(), "必须写明正确性保证：" + s.step());
            assertFalse(s.falsifier().isBlank(), "必须写明什么情况下结论被推翻：" + s.step());
            assertTrue(s.checkpoints().stream().allMatch(c -> !c.criterion().isBlank()
                            && !c.expected().isBlank() && !c.observed().isBlank()),
                    "核对点须有准则/期望/观测：" + s.step());
        }

        // 控制变量算子也要逐步留痕（3.STRIP_META 等）
        assertTrue(report.recognitionSteps().stream().anyMatch(s -> s.step().startsWith("3.")));

        Map<String, Object> snap = report.snapshot();
        assertTrue((Boolean) snap.get("recognitionExplicit"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> steps = (List<Map<String, Object>>) snap.get("recognitionSteps");
        assertEquals(report.recognitionSteps().size(), steps.size());
        assertTrue(steps.stream().allMatch(m -> Boolean.TRUE.equals(m.get("selfContained"))));
        @SuppressWarnings("unchecked")
        Map<String, Object> guarantee = (Map<String, Object>) snap.get("recognitionGuarantee");
        assertEquals("NONE", guarantee.get("authorityInferenceByLlm"));
        assertTrue((Boolean) guarantee.get("allSelfContained"));
        assertFalse(snap.containsKey("verdict"));
    }

    @Test
    void humanSummaryLeadsWithConclusionAndStepNumbersStayConsistent() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        VerificationReport report = probe.verify(fx.transcript(), fx.bundle());
        probe.applyMutations(report, lab.run(fx.transcript(), fx.bundle()));

        Map<String, Object> snap = report.snapshot();
        @SuppressWarnings("unchecked")
        Map<String, Object> hs = (Map<String, Object>) snap.get("humanSummary");
        assertNotNull(hs, "人话摘要必须随快照产出");
        assertTrue(String.valueOf(hs.get("headline")).contains("6 步识别过程全部走通"));
        assertTrue(String.valueOf(hs.get("headline")).contains("请人工留意"));
        assertEquals("可采信", hs.get("trust"));
        assertEquals("warn", hs.get("tone"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> attention = (List<Map<String, Object>>) hs.get("attention");
        assertFalse(attention.isEmpty());
        assertTrue(attention.stream().allMatch(a -> !String.valueOf(a.get("title")).isBlank()
                && !String.valueOf(a.get("code")).isBlank()
                && !String.valueOf(a.get("detail")).isBlank()));
        assertTrue(attention.stream().noneMatch(a -> "QUALITY_CONFLICT_MANUAL".equals(a.get("code"))),
                "口径冲突只放「已人工确认」，不混入「请人工留意」");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> confirmed = (List<Map<String, Object>>) hs.get("confirmed");
        assertEquals(1, confirmed.size(), "同一口径冲突只展示一条");
        assertTrue(String.valueOf(confirmed.get(0).get("detail")).contains("956099"));
        assertFalse(hs.containsKey("verdict"));

        Map<String, RecognitionStep> byStep = new java.util.HashMap<>();
        for (RecognitionStep s : report.recognitionSteps()) byStep.put(s.step(), s);

        // 口径一致：步骤 6 的「录音未提及」数必须与绑定结果一致，不能数成告警条数
        RecognitionStep step6 = byStep.get("6");
        assertTrue(step6.inputs().stream().anyMatch(x -> x.contains("2 个录音未提及")));
        assertTrue(step6.conclusion().contains("2 个录音未提及"));
        assertTrue(step6.inputs().stream().noneMatch(x -> x.contains("不可观测=1")));
        assertTrue(step6.conclusion().contains("4 个一致"));
        assertEquals("通过", step6.status());

        // 口径一致：步骤 5 写「项 / 题」实数，不写聚合告警条数
        RecognitionStep step5 = byStep.get("5");
        assertTrue(step5.conclusion().contains("22 项系统数据缺口"));
        assertTrue(step5.conclusion().contains("13 题问卷勾选缺失"));
        assertTrue(step5.conclusion().contains("25 条规则"));

        // 步骤 3 的旧引擎对照写成「已解释」，不出现判定结论词
        RecognitionStep step3 = byStep.get("3");
        assertTrue(step3.checkpoints().stream().anyMatch(c -> c.outcome().contains("已解释")));
        assertTrue(step3.conclusion().contains("已解释"));
        assertFalse(step3.inputs().stream().anyMatch(x -> x.contains("rawVerdict") || x.contains("MANUAL_REVIEW")));

        // 核对点用人话，原始缺陷码只留在技术细节里
        RecognitionStep step1 = byStep.get("1");
        assertTrue(step1.checkpoints().stream().noneMatch(c -> c.expected().contains("ROLE_MARKER_MISSING")
                || c.expected().contains("TIMESTAMP_IN_BODY")));
        assertTrue(step1.checkpoints().stream().anyMatch(c -> "角色标记完整".equals(c.id())
                && c.observed().contains("0 行")));

        assertTrue(report.recognitionSteps().stream().allMatch(s -> s.status() != null && !s.status().isBlank()));
    }

    @Test
    void allFiveDefectClassesAreCoveredByTheCatalog() {
        Map<String, Object> classes = probe.classes();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) classes.get("defectClasses");
        assertEquals(5, list.size());
        assertEquals(DefectDetectionProbe.DEFECT_CLASSES,
                list.stream().map(c -> String.valueOf(c.get("id"))).toList());
        @SuppressWarnings("unchecked")
        List<String> uncovered = (List<String>) classes.get("uncoveredVagueSignals");
        assertFalse(uncovered.contains("一部分"), "「一部分」已纳入含糊应答词库，不再算未覆盖信号");
    }

    @Test
    void spokenVariantsClassifyWithoutNegationLeakage() {
        assertEquals("CLEAR", classifier.classify("嗯，是吧").primary);
        assertEquals("CLEAR", classifier.classify("嗯，是").primary);
        assertEquals("CLEAR", classifier.classify("嗯，知道").primary);
        assertEquals("VAGUE", classifier.classify("知道一部分").primary);
        ResponseClassifier.Classification partial = classifier.classify("嗯，知道一部分");
        assertEquals("VAGUE", partial.primary);
        assertTrue(partial.contains("VAGUE"));

        ResponseClassifier.Classification unknownNeg = classifier.classify("不知道");
        assertTrue(unknownNeg.contains("NEGATIVE"));
        assertFalse(unknownNeg.contains("CLEAR"), "否定词不得因含「知道」被误判为明确应答");
        assertFalse(classifier.classify("不清楚").contains("CLEAR"), "「清楚」不得从否定词里泄漏为明确应答");
        assertFalse(classifier.classify("不了解").contains("CLEAR"), "「了解」不得从否定词里泄漏为明确应答");
    }

    @Test
    void realTranscriptAfterFixesHasNoBlockingDefects() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        VerificationReport report = probe.verify(fx.transcript(), fx.bundle());
        probe.applyMutations(report, lab.run(fx.transcript(), fx.bundle()));

        assertTrue(report.identificationComplete());
        assertTrue(report.blockingFindings().isEmpty(),
                "真实录音上既有阻断级缺陷应已修复：" + report.blockingFindings());
        for (String fixed : List.of("VAGUE_SIGNAL_UNCOVERED", "HIGH_UNKNOWN_RATE",
                "REMEDIATION_CHAIN_TRUNCATED", "RECONFIRM_WITHOUT_VAGUE",
                "FACT_NOT_AUTHORITATIVE", "SALESPERSON_CONFLICT")) {
            assertFalse(hasCode(report, fixed), fixed + " 应已消除：" + report.findings());
        }
        PipelineEvalGate.DefectGateResult g = evalGate.evaluateDefects(report);
        assertTrue(g.passed(), "阻断级缺陷清零后缺陷门禁应放行：" + g.violations());
        assertEquals(0, g.blocking());

        // 剩余 UNKNOWN 应只是日期/致谢等信息性回答，不再包含口语应答变体
        List<Integer> unknownLines = report.findings().stream()
                .filter(f -> "RESPONSE_UNCLASSIFIED".equals(f.code()))
                .flatMap(f -> f.lineNos().stream()).sorted().toList();
        assertEquals(List.of(10, 12, 36), unknownLines);

        // 缺口类缺陷必须聚合，避免逐题/逐字段刷屏
        assertEquals(1, report.findings().stream()
                        .filter(f -> "CHECKED_RESULT_MISSING".equals(f.code())).count(),
                "勾选缺失应聚合为一条");
        assertEquals(1, report.findings().stream()
                        .filter(f -> "AUTHORITATIVE_DATA_GAP".equals(f.code())).count(),
                "数据缺口应聚合为一条");

        // 证据行号必须能回指原始非空行
        String[] lines = fx.transcript().split("\\R", -1);
        for (VerificationReport.Finding f : report.findings()) {
            for (int ln : f.lineNos()) {
                assertTrue(ln >= 1 && ln <= lines.length, "行号越界：" + ln);
                assertFalse(lines[ln - 1].isBlank(), "证据行号指向空行：" + ln);
            }
        }
    }

    @Test
    void classifierAndQuestionUnitsExposeFixedSemantics() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        NormalizedTranscript n = normalizer.normalize(fx.transcript());
        Diagnostics d = inspector.inspect(n, fx.transcript(), fx.bundle());

        Map<Integer, String> primaryByLine = new java.util.TreeMap<>();
        for (Map<String, Object> row : d.getClassifications()) {
            primaryByLine.put(((Number) row.get("lineNo")).intValue(), String.valueOf(row.get("primary")));
        }
        assertEquals("CLEAR", primaryByLine.get(6), "「嗯，是吧」应判为明确应答");
        assertEquals("CLEAR", primaryByLine.get(14), "「嗯，是」应判为明确应答");
        assertEquals("CLEAR", primaryByLine.get(20), "「嗯，是」应判为明确应答");
        assertEquals("VAGUE", primaryByLine.get(24), "「嗯，知道一部分」应判为含糊应答");
        assertEquals("CLEAR", primaryByLine.get(30), "「嗯，知道」应判为明确应答");
        assertEquals("CLEAR", primaryByLine.get(32), "「嗯，是」应判为明确应答");
        assertEquals("NEGATIVE", primaryByLine.get(34), "「没有」按 R17 归否定应答");
        assertEquals(3, primaryByLine.values().stream().filter("UNKNOWN"::equals).count(),
                "仅日期/致谢等信息性回答保持未分类");

        assertEquals("黄新武", n.fact("salesPerson"), "不得把「通过代理人购买了我公司的…」误抓为「购买了我」");

        List<QuestionUnit> built = units.build(n, null, fx.bundle());
        QuestionUnit q3 = built.stream().filter(u -> u.getNo() == 3).findFirst().orElseThrow();
        assertEquals(List.of(10, 12), q3.getResponses().stream().map(QuestionUnit.Response::lineNo).toList(),
                "题3 经「没有听清」澄清后的补充应答应仍属本题");
        assertTrue(q3.getActions().stream().anyMatch(a -> a.lineNo() == 11 && "RECONFIRM".equals(a.type())));

        QuestionUnit q9 = built.stream().filter(u -> u.getNo() == 9).findFirst().orElseThrow();
        assertEquals(List.of(24, 26), q9.getResponses().stream().map(QuestionUnit.Response::lineNo).toList(),
                "题9 再确认后的明确应答应进入同一单元");
        assertTrue(q9.getResponses().stream()
                .anyMatch(r -> r.lineNo() == 24 && "VAGUE".equals(r.category())));
        assertTrue(q9.getResponses().stream()
                .anyMatch(r -> r.lineNo() == 26 && "CLEAR".equals(r.category())));
        assertTrue(q9.getActions().stream().anyMatch(a -> a.lineNo() == 25 && "RECONFIRM".equals(a.type())));

        // 锚点是下一道标准题的坐席句：不得把下一题应答吞进上一题
        QuestionUnit q4 = built.stream().filter(u -> u.getNo() == 4).findFirst().orElseThrow();
        assertTrue(q4.getResponses().stream().anyMatch(r -> r.lineNo() == 14),
                "题4 的客户应答不能被题3 单元吞并");
    }

    @Test
    void bindingRejectedStillProducesVerificationReport() {
        Fixture fx = fixture("ORIGINAL-MIXED-DEMO");
        VerificationReport report = probe.verify(fx.transcript(), fx.bundle());

        assertTrue(hasCode(report, "BINDING_REJECTED"), "跨单混用必须被识别");
        assertTrue(hasCode(report, "BINDING_FIELD_MISMATCH"));
        assertTrue(report.identificationComplete(), "判定被拒时核实报告仍须完整产出");
        assertFalse(report.blockingFindings().isEmpty());

        PipelineEvalGate.DefectGateResult g = evalGate.evaluateDefects(report);
        assertFalse(g.passed(), "未修复的 BLOCKER 缺陷必须阻断发布门禁");
        assertFalse(g.violations().isEmpty());
        assertTrue(g.blocking() > 0);
        assertEquals(VerificationReport.SEV_BLOCKER, g.maxSeverity());

        Map<String, Object> hs = report.humanSummary();
        assertEquals("no", hs.get("tone"));
        assertEquals("暂不可采信", hs.get("trust"));
        assertTrue(String.valueOf(hs.get("headline")).contains("阻断"),
                "有阻断级缺陷时人话摘要必须先说不可采信：" + hs.get("headline"));
    }

    @Test
    void controlVariableLabSeparatesWorkingContractFromLexiconGaps() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        List<ControlVariableLab.Outcome> outcomes = lab.run(fx.transcript(), fx.bundle());
        assertEquals(lab.mutations().size(), outcomes.size());
        assertTrue(outcomes.stream().allMatch(ControlVariableLab.Outcome::asExpected),
                "补词库与修链后 8 个控制变量算子应全部符合预期：" + outcomes.stream()
                        .filter(o -> !o.asExpected()).map(o -> o.id() + "=" + o.note()).toList());

        ControlVariableLab.Outcome dropRole = outcomes.stream()
                .filter(o -> "DROP_ROLE_MARKERS".equals(o.id())).findFirst().orElseThrow();
        assertTrue(dropRole.asExpected(),
                "无角色标记时不得兜底为坐席发言：" + dropRole.note());
        assertEquals(0, ((Number) dropRole.mutated().get("turns")).intValue());

        ControlVariableLab.Outcome allClear = outcomes.stream()
                .filter(o -> "RESPONSE_ALL_CLEAR".equals(o.id())).findFirst().orElseThrow();
        assertTrue(allClear.asExpected(), "「知道」必须判为明确应答：" + allClear.note());

        ControlVariableLab.Outcome allVague = outcomes.stream()
                .filter(o -> "RESPONSE_ALL_VAGUE".equals(o.id())).findFirst().orElseThrow();
        assertTrue(allVague.asExpected(),
                "补入「一部分」后「知道一部分」应判为含糊应答：" + allVague.note());
        assertEquals(0, ((Number) allVague.mutated().get("unknown")).intValue());
        assertEquals(16, ((Number) allVague.mutated().get("vague")).intValue());
        assertEquals("D3-LEXICON-VAGUE", allVague.defectCode());
        assertEquals(VerificationReport.SEV_INFO, allVague.severity());
        assertEquals(DiffAttributor.LAYER_LEXICON, allVague.attribution());

        ControlVariableLab.Outcome stripMeta = outcomes.stream()
                .filter(o -> "STRIP_META".equals(o.id())).findFirst().orElseThrow();
        assertTrue(stripMeta.asExpected(), "元信息剥离不应改变分类与对齐：" + stripMeta.note());

        ControlVariableLab.Outcome stripTs = outcomes.stream()
                .filter(o -> "STRIP_TIMESTAMP".equals(o.id())).findFirst().orElseThrow();
        assertTrue(stripTs.asExpected(),
                "时间戳剥离必须只改一个维度，引擎内部状态应完全不变：" + stripTs.note());
        assertEquals(stripTs.baseline(), stripTs.mutated());
    }

    @Test
    void mutationsAreMergedIntoTheVerificationReport() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        VerificationReport report = probe.verify(fx.transcript(), fx.bundle());
        int before = report.trace().size();
        probe.applyMutations(report, lab.run(fx.transcript(), fx.bundle()));

        assertTrue(report.trace().size() > before, "控制变量轨迹必须并入报告");
        assertTrue(report.trace().stream()
                        .filter(t -> String.valueOf(t.get("step")).startsWith("3."))
                        .allMatch(t -> String.valueOf(t.get("how")).contains("只改一个输入维度")
                                && !String.valueOf(t.get("guarantee")).isBlank()),
                "控制变量轨迹同样必须写明如何变异与预期判据");
        VerificationReport.Finding lexVague = report.findings().stream()
                .filter(f -> "D3-LEXICON-VAGUE".equals(f.code())).findFirst().orElseThrow();
        assertEquals(VerificationReport.SEV_INFO, lexVague.severity(), "控制变量成立后不再阻断");
        assertTrue(report.identificationComplete());
        assertTrue(report.blockingFindings().isEmpty());
    }

    @Test
    void regressionCasesCarryDefectOriginAndAuthoritativeLabelBasis() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        VerificationReport report = probe.verify(fx.transcript(), fx.bundle());
        probe.applyMutations(report, lab.run(fx.transcript(), fx.bundle()));

        var cases = regression.fromFindings(report, fx.transcript());
        assertFalse(cases.isEmpty(), "每条带回归用例建议的缺陷都应生成用例");
        for (var c : cases) {
            assertEquals("MANUAL_REVIEW", c.expectedVerdict(),
                    "缺陷修复前不得给出 PASS，标签不得来自引擎输出");
            assertEquals("DEFECT_PROBE", c.source());
            assertTrue(String.valueOf(c.metadata().get("origin")).length() > 0);
            assertTrue(String.valueOf(c.metadata().get("labelBasis")).contains("权威基准"));
            assertNotNull(c.metadata().get("defectClass"));
        }
    }

    @Test
    void emptyTranscriptIsRejectedByContractNotSilentlyPassed() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        VerificationReport report = probe.verify("", fx.bundle());
        assertTrue(report.identificationComplete());
        assertEquals(0, ((Number) report.benchmark().get("turns")).intValue());
        assertTrue(hasCode(report, "BINDING_REJECTED"), "空输入不得被当作同案例放行");
    }

    @Test
    void verificationRequiresAuthoritativeBundle() {
        assertThrows(IllegalArgumentException.class, () -> probe.verify("坐席：您好。", null));
    }

    @Test
    void everyMainStepCarriesCaseLevelEvidenceNotJustStatistics() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        VerificationReport report = probe.verify(fx.transcript(), fx.bundle());
        probe.applyMutations(report, lab.run(fx.transcript(), fx.bundle()));

        List<RecognitionStep> main = report.recognitionSteps().stream()
                .filter(s -> !s.step().contains(".")).toList();
        assertEquals(6, main.size());
        for (RecognitionStep s : main) {
            assertFalse(s.caseEvidence().isEmpty(), "第" + s.step() + "步缺用例级明细，只有统计无法复核");
            for (RecognitionStep.CaseTable t : s.caseEvidence()) {
                assertNotNull(t.title());
                assertFalse(t.columns().isEmpty(), "明细表缺表头：" + t.title());
                assertFalse(t.rows().isEmpty(), "明细表为空：" + t.title());
                for (List<String> r : t.rows()) {
                    assertEquals(t.columns().size(), r.size(), "明细行列数不匹配：" + t.title());
                }
            }
        }
        // 具体断言：步1的逐句解析必须真的列出本用例的每一行，而不是只写「32 句」
        RecognitionStep step1 = main.get(0);
        RecognitionStep.CaseTable turns = step1.caseEvidence().stream()
                .filter(t -> t.title().contains("逐句解析")).findFirst().orElseThrow();
        long agentRows = turns.rows().stream().filter(r -> r.size() > 1 && "坐席".equals(r.get(1))).count();
        assertTrue(agentRows >= 10, "逐句明细里坐席发言过少，疑似只给了统计：" + agentRows);
        assertTrue(turns.rows().stream().anyMatch(r -> !r.isEmpty() && r.get(0).matches("L\\d+")),
                "明细行必须能回指原文行号");

        // 步6的绑定逐键表必须有系统期望与录音观测两列
        RecognitionStep step6 = main.get(5);
        RecognitionStep.CaseTable binds = step6.caseEvidence().stream()
                .filter(t -> t.title().contains("绑定键")).findFirst().orElseThrow();
        assertTrue(binds.columns().contains("系统期望") && binds.columns().contains("录音观测"));
        assertFalse(binds.rows().isEmpty());
    }

    @Test
    void humanSummaryScopesTrustAndSurfacesBlockingReasons() {
        Fixture fx = fixture("ORIGINAL-2026-YINAIHUA");
        VerificationReport same = probe.verify(fx.transcript(), fx.bundle());
        Map<String, Object> ok = same.humanSummary();
        assertTrue(String.valueOf(ok.get("headline")).contains("不代表这单合规或违规"),
                "headline 必须限定适用范围，避免被读成合规结论");
        assertEquals("可采信", ok.get("trust"));
        assertTrue(String.valueOf(ok.get("trustScope")).contains("识别"),
                "必须明示 trust 只覆盖识别过程");
        assertTrue(((List<?>) ok.get("blockingReasons")).isEmpty());

        Fixture mixed = fixture("ORIGINAL-MIXED-DEMO");
        VerificationReport bad = probe.verify(mixed.transcript(), mixed.bundle());
        Map<String, Object> no = bad.humanSummary();
        assertEquals("暂不可采信", no.get("trust"));
        List<?> reasons = (List<?>) no.get("blockingReasons");
        assertFalse(reasons.isEmpty(), "不可采信必须在首屏给出原因");
        assertTrue(String.valueOf(reasons.get(0)).contains("不一致")
                        || String.valueOf(reasons.get(0)).contains("绑定"),
                "阻断原因应是可读的人话，不是缺陷码");
        // 未通过步骤的显示结论必须带原因，不能只说「详见缺陷清单」
        for (RecognitionStep s : bad.recognitionSteps()) {
            Map<String, Object> snap = s.snapshot();
            if ("未通过".equals(snap.get("status"))) {
                String shown = String.valueOf(snap.get("displayConclusion"));
                assertTrue(shown.contains("原因") || shown.contains("不一致"),
                        "未通过步骤必须告诉人为什么：" + s.name());
            }
        }
    }
}
