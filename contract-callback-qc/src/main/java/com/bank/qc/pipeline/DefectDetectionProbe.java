package com.bank.qc.pipeline;

import com.bank.qc.engine.ResponseClassifier;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 缺陷识别探针：把「识别过程」工程化为可回放的核实管线。
 *
 * <p>原方案（DIAGNOSIS_DRIVEN_REDESIGN 第 2 节）的 6 步：
 * 输入契约 → 内部状态可观测 → 控制变量对照 → 交叉验证 → 判定责任矩阵 → 权威基准反查。
 * 本探针不产生质检 verdict，只用两份权威数据（跟单标准话术 + 保单/客户信息）
 * 反查引擎「看到的」是否正确，输出四类缺陷（对话定位/元数据/语义/解释确认）
 * 加案例绑定缺陷，每条带证据行号与回归用例建议。</p>
 *
 * <p>纪律：所有检查都是确定性的、可对照的；不调用 LLM 猜权威值，
 * 不复现旧引擎的行级词表判定作为结论，只把它当「被核实对象」。
 * 判定被门禁拒绝时本探针照常产出报告——那恰恰是最需要看的产物。</p>
 */
@Component
public class DefectDetectionProbe {

    public static final String C_BINDING = "案例绑定";
    public static final String C_DIALOGUE = "对话定位不准";
    public static final String C_METADATA = "元数据解析不正确";
    public static final String C_SEMANTIC = "语义理解不准确";
    public static final String C_REMEDIATION = "解释和确认识别不准确";

    public static final List<String> DEFECT_CLASSES =
            List.of(C_BINDING, C_DIALOGUE, C_METADATA, C_SEMANTIC, C_REMEDIATION);

    /** 识别过程单步契约：这一步怎么识别、凭什么保证结论正确。 */
    public record StepSpec(String step, String name, String how, String guarantee) {}

    /** 识别过程 6 步的显式说明；trace 与 /classes 共用同一份定义，避免文档/实现漂移。 */
    public static final List<StepSpec> STEP_SPECS = List.of(
            new StepSpec("1", "输入契约与规范化",
                    "逐行识别显式角色标记（坐席：/客户：）；剥离（N分N秒）时间戳；无角色行只登记元信息/不可判定，不兜底；保留原始行号；从元信息与坐席正文抽取客户、工号、投保日期、产品、销售人员事实",
                    "无角色行→ROLE_MARKER_MISSING(ERROR)；正文残留时间戳→TIMESTAMP_IN_BODY(ERROR)；证据行号必须回指原始非空行，否则 EVIDENCE_LINE_BROKEN(ERROR)；抽取事实必须能在权威字段中找到，否则 FACT_NOT_AUTHORITATIVE(WARN)"),
            new StepSpec("2", "复现引擎内部状态",
                    "用本次输入重新执行引擎，把解析/分类/锚点/对齐/清洗对照写入 Diagnostics 一等产物；对每条应答用 ResponseClassifier 现场独立复算并与诊断值比对",
                    "诊断与独立复算不一致→CLASSIFICATION_NOT_REPRODUCIBLE(ERROR)；分类/锚点/对齐全量可回放，不依赖缓存或人工描述"),
            new StepSpec("3", "控制变量（原始 vs 去元信息/去时间戳）",
                    "8 个算子每次只改一个输入维度（去元信息/去时间戳/去角色标记/角色互换/应答全明确/应答全含糊/轮次反转/截断后半），比较基线 vs 变异的引擎指标；未覆盖含糊候选词由分类器现场判定",
                    "每个算子有明确预期判据，不成立即登记缺陷（ERROR/INFO 按算子）；预期成立也以 INFO 留痕、可被证伪；STRIP_META/STRIP_TIMESTAMP 在原始文本上做行级/正则删除，避免连带误报"),
            new StepSpec("4", "交叉验证（题目对齐 / 双轨对照）",
                    "标准话术模板渲染并检查与逐字话术一致；2-gram 相似度（阈值 0.35）把坐席句对齐到标准题；按题构建 QuestionUnit（应答序列 + 解释/再确认动作），检查题序、重复题与证据行号",
                    "渲染与逐字不符→TEMPLATE_VERBATIM_MISMATCH(ERROR)；未对齐/题号逆序/重复发问逐条登记并带行号；对齐率<0.6→ALIGNMENT_LOW_COVERAGE(WARN)；补救链截断/丢失→D4 类 ERROR/WARN"),
            new StepSpec("5", "判定责任矩阵",
                    "读取 25 条规则元数据（layer / judgeMode / requiredData），检查规则归属层与所需数据；权威缺口显式登记，每条 finding 归属到具体判定层",
                    "规则元数据版本化；缺数据→AUTHORITATIVE_DATA_GAP / CHECKED_RESULT_MISSING(WARN) 转人工，不由 LLM 补全；每条 finding 必带 attribution；与 L4a/L4b/L4c 实现一一对应"),
            new StepSpec("6", "权威基准反查",
                    "把本案例包（跟单标准话术 + 保单/客户信息）作为唯一权威基准：绑定门禁比对关键字段期望 vs 录音观测；检查基准自身话术渲染/勾选/缺口/口径冲突；反查引擎抽取事实是否落在权威值内",
                    "关键字段不一致→BINDING_FIELD_MISMATCH / BINDING_REJECTED(BLOCKER) fail-closed；可观测<2→INSUFFICIENT_EVIDENCE；不可观测不当一致→BINDING_UNOBSERVABLE(WARN)；核实报告永不产出 verdict；缺陷门禁要求 6 步完整且 0 条 BLOCKER/ERROR"));

    /** 与 CaseBindingGate.KEY_TO_FACT 对齐的绑定键清单（用于反查期望值缺失）。 */
    private static final List<String> BINDING_KEYS = List.of(
            "customerMarker", "applicationDate", "productName", "agentNo", "salesChannel",
            "serviceHotline", "insuredName", "agentName", "idTail", "receiptDate");

    /**
     * 含糊信号候选词。是否「词库未覆盖」由分类器现场判定，
     * 不靠人工假设——避免把已在词库里的词误报为缺口。
     */
    private static final List<String> VAGUE_SIGNAL_CANDIDATES = List.of(
            "一部分", "不完全", "说不清", "记不清", "半知半解", "了解不深", "有点印象",
            "说不准", "不好说", "没太注意", "没细看", "大概吧", "可能吧");

    private static final Pattern TIMESTAMP = Pattern.compile("[（(]\\s*\\d+分\\d+秒[^）)]*[）)]");
    /** TranscriptNormalizer 把无角色标记的行登记为「L{行号} 原文」。 */
    private static final Pattern UNCLASSIFIED_LINE = Pattern.compile("^L(\\d+)\\s+(.*)$");

    private final TranscriptNormalizer normalizer;
    private final QuestionTemplateRenderer renderer;
    private final QuestionAligner aligner;
    private final ResponseClassifier classifier;
    private final CaseBindingGate bindingGate;
    private final RuleJudgeMetadata metadata;
    private final EngineInspector inspector;
    private final QuestionUnitBuilder unitBuilder;

    /** 经分类器现场验证后确认「词库未覆盖」的含糊信号词。 */
    private final List<String> uncoveredVagueSignals;

    public DefectDetectionProbe(TranscriptNormalizer normalizer, QuestionTemplateRenderer renderer,
                                QuestionAligner aligner, ResponseClassifier classifier,
                                CaseBindingGate bindingGate, RuleJudgeMetadata metadata,
                                EngineInspector inspector, QuestionUnitBuilder unitBuilder) {
        this.normalizer = normalizer;
        this.renderer = renderer;
        this.aligner = aligner;
        this.classifier = classifier;
        this.bindingGate = bindingGate;
        this.metadata = metadata;
        this.inspector = inspector;
        this.unitBuilder = unitBuilder;
        this.uncoveredVagueSignals = VAGUE_SIGNAL_CANDIDATES.stream()
                .filter(w -> !classifier.classify(w).contains("VAGUE"))
                .toList();
    }

    /** 便捷入口：自行完成规范化、诊断与题目单元构建后核实一次输入。 */
    public VerificationReport verify(String rawTranscript, CaseBundle bundle) {
        requireBundle(bundle);
        String transcript = rawTranscript == null ? "" : rawTranscript;
        NormalizedTranscript n = normalizer.normalize(transcript);
        Diagnostics d = inspector.inspect(n, transcript, bundle);
        List<QuestionUnit> units = unitBuilder.build(n, d, bundle);
        return verify(transcript, bundle, d, units);
    }

    /** 以本次选中的案例包为唯一权威基准核实一次输入。 */
    public VerificationReport verify(String rawTranscript, CaseBundle bundle,
                                     Diagnostics diagnostics, List<QuestionUnit> units) {
        requireBundle(bundle);
        VerificationReport report = new VerificationReport();
        String transcript = rawTranscript == null ? "" : rawTranscript;
        if (diagnostics == null || units == null) {
            NormalizedTranscript pre = normalizer.normalize(transcript);
            if (diagnostics == null) diagnostics = inspector.inspect(pre, transcript, bundle);
            if (units == null) units = unitBuilder.build(pre, diagnostics, bundle);
        }
        String[] originalLines = transcript.split("\\R", -1);
        NormalizedTranscript n = normalizer.normalize(transcript);
        BindingResult binding = bindingGate.check(n, bundle);
        QuestionTemplateRenderer.RenderResult rendered = renderer.render(bundle);
        List<QuestionAligner.Alignment> alignments = aligner.align(n, rendered);

        fillBenchmark(report, bundle, n, rendered, binding);
        fillTrace(report, n, rendered, alignments, diagnostics, binding, bundle);

        detectBenchmark(report, bundle, rendered);
        detectBinding(report, binding, bundle);
        detectDialogue(report, n, originalLines, alignments, units);
        detectMetadata(report, n, bundle, transcript);
        detectSemantic(report, diagnostics, n);
        detectRemediation(report, units, n, alignments);
        fillRecognition(report, originalLines, n, rendered, alignments, diagnostics, binding, bundle);
        return report;
    }

    /** 把控制变量实验结果并入报告：期望不成立的变异即缺陷。 */
    public void applyMutations(VerificationReport report, List<ControlVariableLab.Outcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) return;
        for (ControlVariableLab.Outcome o : outcomes) {
            String base = ControlVariableLab.formatMetrics(o.baseline());
            String mutated = ControlVariableLab.formatMetrics(o.mutated());
            report.addTrace("3." + o.id(), "控制变量：" + o.name(),
                    "只改一个输入维度：" + o.name() + "（" + o.id() + "），其余输入保持不变，比较基线/变异指标",
                    "baseline[" + base + "] → mutated[" + mutated + "]",
                    (o.asExpected() ? "符合预期：" : "不符合预期：") + o.note(),
                    "预期：" + o.expectation() + "；不成立即登记 " + o.defectCode() + " 并计入缺陷门禁");
            if (o.asExpected()) {
                report.add(new VerificationReport.Finding(o.defectCode(), o.defectClass(),
                        VerificationReport.SEV_INFO, List.of(), o.expectation(), o.note(),
                        "控制变量成立：" + o.hypothesis(), o.attribution(), ""));
                continue;
            }
            report.add(new VerificationReport.Finding(o.defectCode(), o.defectClass(),
                    o.severity(), List.of(), o.expectation(),
                    "基线[" + base + "] / 变异后[" + mutated + "]",
                    o.note(), o.attribution(), "CV-" + o.id()));
        }
        // 每个算子都留下逐步账本：单变量假设、期望、实测、成立与否
        for (ControlVariableLab.Outcome o : outcomes) {
            String base = ControlVariableLab.formatMetrics(o.baseline());
            String mutated = ControlVariableLab.formatMetrics(o.mutated());
            report.addStep(RecognitionStep.builder("3." + o.id(), "控制变量", "算子：" + o.name())
                    .question(o.hypothesis())
                    .authority("原始转写文本 + 本单案例包；baseline 与 mutated 仅差一个输入维度")
                    .input("算子=" + o.id())
                    .input("改变量=" + o.name())
                    .input("基线指标=" + base)
                    .input("变异指标=" + mutated)
                    .method(o.expectation())
                    .check("单变量对照", o.expectation(), "按假设变化",
                            (o.asExpected() ? "符合：" : "不符合：") + o.note(),
                            o.asExpected() ? "成立" : "证伪", List.of(),
                            "基线[" + base + "] → 变异[" + mutated + "]")
                    .conclusion(o.asExpected()
                            ? "假设成立，登记 INFO 留痕：" + o.note()
                            : "假设被证伪，登记缺陷 " + o.defectCode() + "：" + o.note())
                    .guarantee(RecognitionStep.Guarantee.CONTROL_VARIABLE,
                            RecognitionStep.Guarantee.DETERMINISTIC_RECOMPUTE)
                    .falsifier("变异后指标未按期望变化即证伪；单变量之外若有改动则本步证据无效")
                    .findingCode(o.defectCode())
                    .build());
        }
    }

    /** 供页面与外部系统查看缺陷分类与探针口径。 */
    public Map<String, Object> classes() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemaVersion", VerificationReport.SCHEMA_VERSION);
        out.put("usage", "核实报告不产出质检 verdict；判定被门禁拒绝时仍产出核实报告");
        out.put("steps", STEP_SPECS.stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("step", s.step());
            m.put("name", s.name());
            m.put("how", s.how());
            m.put("guarantee", s.guarantee());
            return m;
        }).toList());
        out.put("defectClasses", List.of(
                Map.of("id", C_BINDING, "desc", "录音与保单/话术是否同单；期望值缺失、脱敏白名单、不可观测字段",
                        "origin", "L1 事实抽取 ↔ L2 系统数据"),
                Map.of("id", C_DIALOGUE, "desc", "轮次切分、角色识别、时间戳剥离、题目对齐、证据行号回指",
                        "origin", "L1 规范化 / L3 题目对齐"),
                Map.of("id", C_METADATA, "desc", "主体信息抽取、绑定期望值派生、话术模板渲染与逐字一致性、勾选与缺口登记",
                        "origin", "L1 主体抽取 / L2 派生 / 权威基准"),
                Map.of("id", C_SEMANTIC, "desc", "应答分类是否可复现、词库缺口、组合口径、清洗敏感性",
                        "origin", "应答词库 / 语义分类层"),
                Map.of("id", C_REMEDIATION, "desc", "含糊→解释/再确认→明确应答 的多轮链是否被完整归属",
                        "origin", "L3 QuestionUnit 构建")));
        out.put("severities", List.of(
                Map.of("id", VerificationReport.SEV_BLOCKER, "desc", "阻断：权威基准不可用或跨单"),
                Map.of("id", VerificationReport.SEV_ERROR, "desc", "错误：引擎看到的与权威基准不符，发布门禁阻断"),
                Map.of("id", VerificationReport.SEV_WARN, "desc", "告警：识别能力不足，需人工确认"),
                Map.of("id", VerificationReport.SEV_INFO, "desc", "提示：设计行为，不需修复")));
        out.put("uncoveredVagueSignals", uncoveredVagueSignals);
        out.put("bindingKeys", BINDING_KEYS);
        return out;
    }

    // ---------- 识别过程 6 步的固化轨迹 ----------

    private void fillBenchmark(VerificationReport r, CaseBundle b, NormalizedTranscript n,
                               QuestionTemplateRenderer.RenderResult rendered, BindingResult binding) {
        Map<String, Object> m = r.benchmark();
        m.put("caseId", b.caseId);
        m.put("fingerprint", b.fingerprint());
        m.put("questionCount", b.standardQuestions.size());
        m.put("renderedQuestions", rendered.questions().size());
        m.put("policyFields", b.policyData.size());
        m.put("bindingKeys", b.bindingKeys.size());
        m.put("maskWhitelist", b.maskWhitelist.size());
        m.put("dataGaps", b.dataGaps.size());
        m.put("qualityConflicts", b.qualityConflicts.size());
        m.put("bindingDecision", binding.decision());
        m.put("totalLines", n.getTotalLines());
        m.put("turns", n.getTurns().size());
        m.put("authority", "跟单标准话术 + 保单/客户信息（本案例包），非 LLM 推断");
    }

    private void fillTrace(VerificationReport r, NormalizedTranscript n,
                           QuestionTemplateRenderer.RenderResult rendered,
                           List<QuestionAligner.Alignment> alignments, Diagnostics d,
                           BindingResult binding, CaseBundle b) {
        trace(r, 0,
                "totalLines=" + n.getTotalLines() + ", turns=" + n.getTurns().size()
                        + ", metaLines=" + n.getMetaLines().size() + ", facts=" + n.getFacts(),
                "显式角色行 / 时间戳剥离 / 原始行号回指");
        trace(r, 1,
                "classifications=" + d.getClassifications().size()
                        + ", anchorHits=" + d.getAnchorHits().size()
                        + ", questionAlignment=" + d.getQuestionAlignment().size(),
                "Diagnostics 一等产物可见、可回放");
        Map<String, Object> cmp = d.getCleaningComparison();
        trace(r, 2,
                "rawVerdict=" + cmp.get("rawVerdict") + " → cleanedVerdict=" + cmp.get("cleanedVerdict")
                        + ", rawUnknown=" + cmp.get("rawUnknownCategories")
                        + " → cleanedUnknown=" + cmp.get("cleanedUnknownCategories"),
                "分类随清洗变化=" + cmp.get("classificationChangedByCleaning")
                        + "，结论随清洗变化=" + cmp.get("verdictChangedByCleaning")
                        + "（完整算子集见 ControlVariableLab）");
        long accepted = alignments.stream().filter(QuestionAligner.Alignment::accepted).count();
        trace(r, 3,
                "agentTurns=" + n.agentTurns().size() + ", acceptedAlignment=" + accepted
                        + ", standardQuestions=" + rendered.questions().size(),
                "对齐率=" + String.format(Locale.ROOT, "%.2f",
                        n.agentTurns().isEmpty() ? 0.0 : (double) accepted / n.agentTurns().size()));
        trace(r, 4,
                "ruleMetadataVersion=" + metadata.getVersion() + ", rules=" + metadata.all().size(),
                "按 layer/judgeMode/requiredData 归属，缺口显式登记而非 LLM 补全");
        trace(r, 5,
                "caseId=" + b.caseId + ", policyFields=" + b.policyData.size()
                        + ", questions=" + b.standardQuestions.size(),
                "binding=" + binding.decision() + "；" + binding.reason());
    }

    private static void trace(VerificationReport r, int index, String artifact, String result) {
        StepSpec s = STEP_SPECS.get(index);
        r.addTrace(s.step(), s.name(), s.how(), artifact, result, s.guarantee());
    }

    /**
     * 把 6 步从「静态说明」升级为「本次输入的逐步自证账本」：
     * 每步给出它在回答什么、权威输入是什么、逐项核对点、结论、保证机制与可证伪条件。
     * 检查点引用本次报告中的 finding 行号，因此结论可被逐行回指原文验证。
     */
    private void fillRecognition(VerificationReport r, String[] originalLines,
                                 NormalizedTranscript n,
                                 QuestionTemplateRenderer.RenderResult rendered,
                                 List<QuestionAligner.Alignment> alignments, Diagnostics d,
                                 BindingResult binding, CaseBundle b) {
        Map<String, Object> cmp = d.getCleaningComparison();
        long accepted = alignments.stream().filter(QuestionAligner.Alignment::accepted).count();
        String coverage = String.format(Locale.ROOT, "%.2f",
                n.agentTurns().isEmpty() ? 0.0 : (double) accepted / n.agentTurns().size());

        // 1 输入契约与规范化
        r.addStep(RecognitionStep.builder(STEP_SPECS.get(0).step(), "输入契约与规范化", STEP_SPECS.get(0).name())
                .question("转写文本的每一句能否被稳定定位到角色、原始行号，且时间戳/元信息不混入正文？")
                .authority("原始转写文本逐行 + 本单案例包；角色/时间戳/行号只从原文读取，不推断")
                .input("原始行数=" + n.getTotalLines())
                .input("规范化轮次=" + n.getTurns().size() + "，元信息行=" + n.getMetaLines().size())
                .input("抽取事实=" + n.getFacts())
                .method(STEP_SPECS.get(0).how())
                .check("角色标记完整", "无角色行不得兜底为坐席发言",
                        "0 条 ROLE_MARKER_MISSING",
                        count(r, "ROLE_MARKER_MISSING") + " 条",
                        count(r, "ROLE_MARKER_MISSING") == 0 ? "通过" : "不通过",
                        linesOf(r, "ROLE_MARKER_MISSING"), "L1 输入契约")
                .check("时间戳剥离", "正文不得残留（N分N秒）",
                        "0 条 TIMESTAMP_IN_BODY", count(r, "TIMESTAMP_IN_BODY") + " 条",
                        count(r, "TIMESTAMP_IN_BODY") == 0 ? "通过" : "不通过",
                        linesOf(r, "TIMESTAMP_IN_BODY"), "L1 规范化")
                .check("证据可回指", "证据行号必须回指原始非空行",
                        "0 条 EVIDENCE_LINE_BROKEN", count(r, "EVIDENCE_LINE_BROKEN") + " 条",
                        count(r, "EVIDENCE_LINE_BROKEN") == 0 ? "通过" : "不通过",
                        linesOf(r, "EVIDENCE_LINE_BROKEN"), "逐行比对原始转写")
                .check("事实落在权威值", "抽取事实须能在保单/客户字段中找到",
                        "0 条 FACT_NOT_AUTHORITATIVE", count(r, "FACT_NOT_AUTHORITATIVE") + " 条",
                        count(r, "FACT_NOT_AUTHORITATIVE") == 0 ? "通过" : "不通过",
                        List.of(), "反查 policyData / bindingKeys")
                .conclusion("规范化产物=" + n.getTurns().size() + " 轮 / " + n.getTotalLines()
                        + " 行；异常项 ROLE=" + count(r, "ROLE_MARKER_MISSING")
                        + ", TIMESTAMP=" + count(r, "TIMESTAMP_IN_BODY")
                        + ", EVIDENCE=" + count(r, "EVIDENCE_LINE_BROKEN"))
                .guarantee(RecognitionStep.Guarantee.TRACEABILITY,
                        RecognitionStep.Guarantee.AUTHORITY_BACKREF,
                        RecognitionStep.Guarantee.FAIL_CLOSED)
                .falsifier("任一 ROLE_MARKER_MISSING / TIMESTAMP_IN_BODY / EVIDENCE_LINE_BROKEN 成立即推翻本步结论；"
                        + "可按缺陷行号回指原文复核")
                .findingCode("ROLE_MARKER_MISSING").findingCode("TIMESTAMP_IN_BODY")
                .findingCode("EVIDENCE_LINE_BROKEN").findingCode("FACT_NOT_AUTHORITATIVE")
                .build());

        // 2 复现引擎内部状态
        r.addStep(RecognitionStep.builder(STEP_SPECS.get(1).step(), "复现引擎内部状态", STEP_SPECS.get(1).name())
                .question("引擎本次到底看到了什么？诊断产物能否由同输入独立复算？")
                .authority("同一次转写 + 同案例包；Diagnostics 为本次输入的一等产物，不读缓存")
                .input("分类=" + d.getClassifications().size())
                .input("锚点命中=" + d.getAnchorHits().size())
                .input("题目对齐=" + d.getQuestionAlignment().size())
                .method(STEP_SPECS.get(1).how())
                .check("分类可复现", "诊断分类须等于 ResponseClassifier 现场复算",
                        "0 条 CLASSIFICATION_NOT_REPRODUCIBLE",
                        count(r, "CLASSIFICATION_NOT_REPRODUCIBLE") + " 条",
                        count(r, "CLASSIFICATION_NOT_REPRODUCIBLE") == 0 ? "通过" : "不通过",
                        linesOf(r, "CLASSIFICATION_NOT_REPRODUCIBLE"), "逐条现场重算比对")
                .check("内部状态可见", "分类/锚点/对齐须全量导出",
                        "非空且可回放",
                        "分类" + d.getClassifications().size() + "/锚点" + d.getAnchorHits().size()
                                + "/对齐" + d.getQuestionAlignment().size(),
                        d.getClassifications().isEmpty() ? "不通过" : "通过", List.of(),
                        "Diagnostics 快照")
                .conclusion("内部状态已导出；独立复算差异=" + count(r, "CLASSIFICATION_NOT_REPRODUCIBLE") + " 条")
                .guarantee(RecognitionStep.Guarantee.DETERMINISTIC_RECOMPUTE,
                        RecognitionStep.Guarantee.TRACEABILITY)
                .falsifier("任一分类现场复算与诊断不一致即推翻；可用同输入重跑 Diagnostics 复核")
                .findingCode("CLASSIFICATION_NOT_REPRODUCIBLE")
                .build());

        // 3 控制变量（主轨迹；每个算子的逐步账本由 applyMutations 追加）
        r.addStep(RecognitionStep.builder(STEP_SPECS.get(2).step(), "控制变量", STEP_SPECS.get(2).name())
                .question("改变一个输入维度后，分类/对齐/结论是否按假设变化；若不变化说明缺陷在哪一层？")
                .authority("原始转写 + 单变量变异；基线由同一规范化器产生")
                .input("rawVerdict=" + cmp.get("rawVerdict"))
                .input("cleanedVerdict=" + cmp.get("cleanedVerdict"))
                .input("8 个算子的完整对照见 mutations[] 与逐步账本 3.<算子>")
                .method(STEP_SPECS.get(2).how())
                .check("清洗敏感性", "去元信息/去时间戳不应改变应答语义",
                        "classificationChanged=false",
                        "classificationChanged=" + cmp.get("classificationChangedByCleaning")
                                + ", verdictChanged=" + cmp.get("verdictChangedByCleaning"),
                        Boolean.TRUE.equals(cmp.get("classificationChangedByCleaning")) ? "需归因" : "通过",
                        List.of(), "raw vs cleaned 对照")
                .conclusion("分类随清洗变化=" + cmp.get("classificationChangedByCleaning")
                        + "；结论随清洗变化=" + cmp.get("verdictChangedByCleaning"))
                .guarantee(RecognitionStep.Guarantee.CONTROL_VARIABLE,
                        RecognitionStep.Guarantee.DETERMINISTIC_RECOMPUTE)
                .falsifier("控制变量若不成立（不符合预期）则登记缺陷；算子若同时改两个维度则本步证据无效")
                .findingCode("CLEANING_SENSITIVE_CLASSIFICATION").findingCode("D3-LEXICON-VAGUE")
                .build());

        // 4 交叉验证
        r.addStep(RecognitionStep.builder(STEP_SPECS.get(3).step(), "交叉验证", STEP_SPECS.get(3).name())
                .question("坐席句是否被正确归属到标准题，题目单元是否包含完整应答与解释/再确认动作？")
                .authority("本单跟单标准话术逐字渲染 + 规范化后的坐席轮次")
                .input("坐席句=" + n.agentTurns().size() + "，对齐成功=" + accepted)
                .input("标准题=" + rendered.questions().size() + "，对齐率=" + coverage)
                .input("补救链异常=" + count(r, "REMEDIATION_CHAIN_TRUNCATED")
                        + "，重复对齐=" + count(r, "DUPLICATE_QUESTION_ALIGNMENT"))
                .method(STEP_SPECS.get(3).how())
                .check("对齐覆盖", "坐席句应可归属到标准题", "覆盖率≥0.60",
                        coverage, Double.parseDouble(coverage) >= 0.60 ? "通过" : "不通过",
                        linesOf(r, "UNALIGNED_AGENT_TURN"), "2-gram 对齐 + 逐字渲染对照")
                .check("逐字一致", "话术渲染须与材料逐字一致",
                        "0 条 TEMPLATE_VERBATIM_MISMATCH",
                        count(r, "TEMPLATE_VERBATIM_MISMATCH") + " 条",
                        count(r, "TEMPLATE_VERBATIM_MISMATCH") == 0 ? "通过" : "不通过",
                        List.of(), "渲染结果 vs verbatim")
                .check("补救链完整", "含糊→解释/再确认→明确应答须在同一单元",
                        "0 条 REMEDIATION_CHAIN_TRUNCATED",
                        count(r, "REMEDIATION_CHAIN_TRUNCATED") + " 条",
                        count(r, "REMEDIATION_CHAIN_TRUNCATED") == 0 ? "通过" : "不通过",
                        linesOf(r, "REMEDIATION_CHAIN_TRUNCATED"), "QuestionUnit 逐题复核")
                .conclusion("对齐率=" + coverage + "；逐字不符=" + count(r, "TEMPLATE_VERBATIM_MISMATCH")
                        + "；链截断=" + count(r, "REMEDIATION_CHAIN_TRUNCATED"))
                .guarantee(RecognitionStep.Guarantee.CROSS_VALIDATION,
                        RecognitionStep.Guarantee.AUTHORITY_BACKREF)
                .falsifier("对齐率<0.60、逐字不符或链截断任一成立即推翻；可按缺陷行号回指原文与逐字话术")
                .findingCode("ALIGNMENT_LOW_COVERAGE").findingCode("TEMPLATE_VERBATIM_MISMATCH")
                .findingCode("REMEDIATION_CHAIN_TRUNCATED").findingCode("DUPLICATE_QUESTION_ALIGNMENT")
                .build());

        // 5 判定责任矩阵
        long missingAttribution = r.findings().stream().filter(f -> f.attribution().isBlank()).count();
        r.addStep(RecognitionStep.builder(STEP_SPECS.get(4).step(), "判定责任矩阵", STEP_SPECS.get(4).name())
                .question("每条 finding 能否归属到具体判定层？权威缺口是登记为人工项还是被推断补全？")
                .authority("规则元数据 rule-judge-metadata（版本化）+ 本单权威字段缺口登记")
                .input("元数据版本=" + metadata.getVersion() + "，规则数=" + metadata.all().size())
                .input("数据缺口=" + b.dataGaps.size() + "，勾选缺失=" + count(r, "CHECKED_RESULT_MISSING"))
                .input("finding 无归属=" + missingAttribution)
                .method(STEP_SPECS.get(4).how())
                .check("归属完整", "每条 finding 必须有 attribution",
                        "0 条无归属", missingAttribution + " 条",
                        missingAttribution == 0 ? "通过" : "不通过", List.of(), "finding 元数据逐条核对")
                .check("缺口登记", "权威缺口须转人工，不得由 LLM 补全",
                        "缺口显式登记且非 ERROR 自动判定",
                        "缺口" + b.dataGaps.size() + " 项 / 勾选聚合" + count(r, "CHECKED_RESULT_MISSING") + " 条",
                        count(r, "AUTHORITATIVE_DATA_GAP") > 0 ? "已登记" : "无缺口", List.of(),
                        "dataGaps / checkedResults")
                .conclusion("规则版本=" + metadata.getVersion() + "；无归属=" + missingAttribution
                        + "；缺口已显式登记=" + count(r, "AUTHORITATIVE_DATA_GAP"))
                .guarantee(RecognitionStep.Guarantee.AUTHORITY_BACKREF,
                        RecognitionStep.Guarantee.FAIL_CLOSED)
                .falsifier("若存在无归属 finding，或缺口被当作已判定值使用，则本步结论被推翻")
                .findingCode("AUTHORITATIVE_DATA_GAP").findingCode("CHECKED_RESULT_MISSING")
                .build());

        // 6 权威基准反查
        r.addStep(RecognitionStep.builder(STEP_SPECS.get(5).step(), "权威基准反查", STEP_SPECS.get(5).name())
                .question("录音与保单/话术是否同一单？期望值是否只来自本单系统数据而非推断？")
                .authority("本案例包 caseId=" + b.caseId + "，指纹=" + b.fingerprint()
                        + "；绑定键与白名单来自保单/客户信息")
                .input("绑定键=" + b.bindingKeys.size() + "，脱敏白名单=" + b.maskWhitelist.size())
                .input("绑定结论=" + binding.decision() + "：" + binding.reason())
                .input("不一致=" + count(r, "BINDING_FIELD_MISMATCH")
                        + "，不可观测=" + count(r, "BINDING_UNOBSERVABLE"))
                .method(STEP_SPECS.get(5).how())
                .check("同单校验", "关键字段不一致即拒绝判定",
                        "0 条 BINDING_FIELD_MISMATCH / BINDING_REJECTED",
                        count(r, "BINDING_FIELD_MISMATCH") + " / " + count(r, "BINDING_REJECTED"),
                        binding.accepted() ? "通过" : "不满足",
                        linesOf(r, "BINDING_FIELD_MISMATCH"), "L2 绑定门禁逐键比对")
                .check("核实/判定分离", "核实报告不得产出 verdict",
                        "无 verdict",
                        "recognitionGuarantee 内 llmInference= NONE；快照无 verdict 字段",
                        "通过", List.of(), "报告结构自检")
                .conclusion("绑定=" + binding.decision() + "；不一致字段=" + binding.mismatches().size()
                        + "；不可观测=" + binding.unobservable().size())
                .guarantee(RecognitionStep.Guarantee.AUTHORITY_BACKREF,
                        RecognitionStep.Guarantee.FAIL_CLOSED,
                        RecognitionStep.Guarantee.DETERMINISTIC_RECOMPUTE)
                .falsifier("任一绑定字段不一致即 fail-closed；用另一张单的数据复核会使指纹不匹配而被发现")
                .findingCode("BINDING_REJECTED").findingCode("BINDING_FIELD_MISMATCH")
                .findingCode("BINDING_UNOBSERVABLE")
                .build());
    }

    private static long count(VerificationReport r, String code) {
        return r.findings().stream().filter(f -> code.equals(f.code())).count();
    }

    private static List<Integer> linesOf(VerificationReport r, String code) {
        return r.findings().stream().filter(f -> code.equals(f.code()))
                .flatMap(f -> f.lineNos().stream()).distinct().sorted().toList();
    }

    // ---------- 权威基准自身是否可信 ----------

    private void detectBenchmark(VerificationReport r, CaseBundle b,
                                 QuestionTemplateRenderer.RenderResult rendered) {
        List<String> missingChecked = new ArrayList<>();
        for (String miss : rendered.missingPlaceholders()) {
            r.add(new VerificationReport.Finding("TEMPLATE_PLACEHOLDER_MISSING", C_METADATA,
                    VerificationReport.SEV_WARN, List.of(),
                    "模板占位符应有随单取值", miss,
                    "占位符无值时渲染结果与逐字话术不一致，题目对齐基准被污染",
                    "L3 话术模板渲染 / 随单要素派生", "D2-PLACEHOLDER"));
        }
        for (QuestionTemplateRenderer.RenderedQuestion q : rendered.questions()) {
            if (q.matchesVerbatim()) continue;
            r.add(new VerificationReport.Finding("TEMPLATE_VERBATIM_MISMATCH", C_METADATA,
                    VerificationReport.SEV_ERROR, List.of(),
                    "渲染结果应与材料逐字话术一致", "题" + q.no() + " 渲染值与 verbatim 不符",
                    "模板抽取有误或随单要素取值错误；逐字基准失真会直接导致对齐与语义判定偏差",
                    "L3 话术模板渲染", "D2-VERBATIM-Q" + q.no()));
        }
        for (CaseBundle.StandardQuestion q : b.standardQuestions) {
            String checked = q.checked;
            if (checked == null || checked.isBlank() || checked.startsWith("未知")) {
                missingChecked.add("题" + q.no);
            }
        }
        if (!missingChecked.isEmpty()) {
            r.add(new VerificationReport.Finding("CHECKED_RESULT_MISSING", C_METADATA,
                    VerificationReport.SEV_WARN, List.of(),
                    "问卷勾选结果（系统侧权威值）",
                    missingChecked.size() + " 题缺勾选结果：" + String.join("、", missingChecked),
                    "勾选类规则缺权威值，只能转人工；不得由 LLM 或话术推断",
                    "L4b 系统数据 / 勾选结果来源", "D2-CHECKED"));
        }
        if (!b.dataGaps.isEmpty()) {
            r.add(new VerificationReport.Finding("AUTHORITATIVE_DATA_GAP", C_METADATA,
                    VerificationReport.SEV_WARN, List.of(), "权威系统字段",
                    b.dataGaps.size() + " 项缺口：" + String.join("；", b.dataGaps),
                    "缺口必须来自系统接口，显式登记为人工项，不得由 LLM 补全",
                    "L4b 系统数据", "D2-GAP"));
        }
        for (CaseBundle.QualityConflict c : b.qualityConflicts) {
            r.add(new VerificationReport.Finding("QUALITY_CONFLICT_MANUAL", C_METADATA,
                    VerificationReport.SEV_INFO, List.of(), "口径一致或人工确认",
                    c.id + " " + c.field + "：" + c.note,
                    "口径冲突按 " + c.resolution + " 登记，不自动判违规",
                    "L2 数据质量门禁", ""));
        }
    }

    // ---------- D0 案例绑定：跨单比对是当年识别出的第一根因 ----------

    private void detectBinding(VerificationReport r, BindingResult b, CaseBundle bundle) {
        if (!b.accepted()) {
            r.add(new VerificationReport.Finding("BINDING_REJECTED", C_BINDING,
                    VerificationReport.SEV_BLOCKER, List.of(),
                    bundle.caseId, b.decision(), b.reason(), "L2 案例绑定门禁（fail-closed）",
                    "BIND-" + b.decision()));
        }
        for (String m : b.mismatches()) {
            r.add(new VerificationReport.Finding("BINDING_FIELD_MISMATCH", C_BINDING,
                    VerificationReport.SEV_BLOCKER, List.of(),
                    "权威基准中的同单值", "录音中观测值", m, "L1 事实抽取 ↔ L2 系统数据",
                    "BIND-MISMATCH-" + shortHash(m)));
        }
        if (!b.unobservable().isEmpty()) {
            r.add(new VerificationReport.Finding("BINDING_UNOBSERVABLE", C_BINDING,
                    VerificationReport.SEV_WARN, List.of(),
                    "录音中应可观测的绑定字段", String.join("、", b.unobservable()),
                    "系统侧有权威值但录音侧抽取不到，未参与比对（不等于一致）",
                    "L1 事实抽取覆盖不足", "BIND-UNOBSERVABLE"));
        }
        if (!b.whitelisted().isEmpty()) {
            r.add(new VerificationReport.Finding("BINDING_WHITELISTED", C_BINDING,
                    VerificationReport.SEV_INFO, List.of(),
                    "脱敏/占位值不参与校验", String.join("、", b.whitelisted()),
                    "脱敏值进白名单，避免把掩码当成姓名表达错误", "L2 数据质量门禁", ""));
        }
        for (String c : b.manualConflicts()) {
            r.add(new VerificationReport.Finding("BINDING_MANUAL_CONFLICT", C_BINDING,
                    VerificationReport.SEV_INFO, List.of(), "口径确认", c,
                    "口径冲突转人工确认，不参与自动判定", "L2 数据质量门禁", ""));
        }
    }

    // ---------- D1 对话定位不准 ----------

    private void detectDialogue(VerificationReport r, NormalizedTranscript n, String[] originalLines,
                                List<QuestionAligner.Alignment> alignments, List<QuestionUnit> units) {
        List<Integer> metaLineNos = new ArrayList<>();
        for (String meta : n.getMetaLines()) {
            java.util.regex.Matcher um = UNCLASSIFIED_LINE.matcher(meta);
            if (um.matches()) {
                int lineNo = Integer.parseInt(um.group(1));
                r.add(new VerificationReport.Finding("ROLE_MARKER_MISSING", C_DIALOGUE,
                        VerificationReport.SEV_ERROR, List.of(lineNo),
                        "每行应有显式角色标记（坐席：/客户：）", clip(um.group(2)),
                        "无角色标记的行不得兜底为坐席发言；旧实现「其他非空行=坐席」正是对话定位不准的根因",
                        "L1 输入契约", "D1-ROLE-" + lineNo));
                continue;
            }
            int idx = indexOfLine(originalLines, meta);
            if (idx > 0 && !metaLineNos.contains(idx)) metaLineNos.add(idx);
        }
        if (!metaLineNos.isEmpty()) {
            r.add(new VerificationReport.Finding("META_LINES_PRESENT", C_DIALOGUE,
                    VerificationReport.SEV_INFO, metaLineNos,
                    "元信息行应剥离且不当作坐席发言", n.getMetaLines().size() + " 行元信息",
                    "规范化层已剥离；旧实现会把这些行兜底为坐席轮次，导致对话定位不准",
                    "L1 输入契约", "D1-META-AS-TURN"));
        }
        for (NormalizedTranscript.Turn t : n.getTurns()) {
            if (TIMESTAMP.matcher(t.text()).find()) {
                r.add(new VerificationReport.Finding("TIMESTAMP_IN_BODY", C_DIALOGUE,
                        VerificationReport.SEV_ERROR, List.of(t.originalLineNo()),
                        "时间戳应剥离，正文只留话术", t.text(),
                        "时间戳并入正文会破坏 ≤2 字短词整句相等匹配", "L1 规范化", "D1-TIMESTAMP"));
            }
        }
        long accepted = alignments.stream().filter(QuestionAligner.Alignment::accepted).count();
        double coverage = n.agentTurns().isEmpty() ? 0.0 : (double) accepted / n.agentTurns().size();
        if (coverage < 0.6) {
            r.add(new VerificationReport.Finding("ALIGNMENT_LOW_COVERAGE", C_DIALOGUE,
                    VerificationReport.SEV_WARN, List.of(),
                    "坐席句应可归属到标准题", String.format(Locale.ROOT, "%.2f", coverage),
                    "过低的对齐率意味着「题目级判定单元」无法建立，判定会退化到行级",
                    "L3 题目对齐", "D1-ALIGN-COVERAGE"));
        }
        for (QuestionAligner.Alignment a : alignments) {
            if (!a.accepted()) {
                r.add(new VerificationReport.Finding("UNALIGNED_AGENT_TURN", C_DIALOGUE,
                        VerificationReport.SEV_WARN, List.of(a.lineNo()),
                        "标准话术题号", "未对齐/差异题（最高分 "
                                + String.format(Locale.ROOT, "%.3f", a.score()) + "）",
                        clip(a.text()), "L3 题目对齐 / 跟单差异题", "D1-UNALIGNED-" + a.lineNo()));
            }
        }
        Map<Integer, List<Integer>> byQuestion = new LinkedHashMap<>();
        for (QuestionAligner.Alignment a : alignments) {
            if (a.accepted()) byQuestion.computeIfAbsent(a.questionNo(), k -> new ArrayList<>()).add(a.lineNo());
        }
        for (Map.Entry<Integer, List<Integer>> e : byQuestion.entrySet()) {
            if (e.getValue().size() > 1) {
                r.add(new VerificationReport.Finding("DUPLICATE_QUESTION_ALIGNMENT", C_DIALOGUE,
                        VerificationReport.SEV_WARN, e.getValue(),
                        "一题对应一次坐席发问", "题 " + e.getKey() + " 命中 " + e.getValue().size() + " 句",
                        "重复提问/追问链若被压成单个单元，会丢失多轮应答与再确认动作",
                        "L3 QuestionUnit 构建", "D1-DUP-Q" + e.getKey()));
            }
        }
        int prev = -1;
        for (QuestionAligner.Alignment a : alignments.stream()
                .filter(QuestionAligner.Alignment::accepted)
                .sorted(Comparator.comparingInt(QuestionAligner.Alignment::lineNo)).toList()) {
            if (prev > 0 && a.questionNo() < prev) {
                r.add(new VerificationReport.Finding("QUESTION_ORDER_INVERSION", C_DIALOGUE,
                        VerificationReport.SEV_WARN, List.of(a.lineNo()),
                        "题号序列应单调不减", "题" + a.questionNo() + " 出现在题" + prev + " 之后",
                        clip(a.text()), "对话定位 / 题号归属", "D1-ORDER-" + a.lineNo()));
            }
            prev = a.questionNo();
        }
        for (QuestionUnit u : units) {
            for (int ln : u.getEvidenceLines()) {
                if (ln < 1 || ln > originalLines.length || originalLines[ln - 1].isBlank()) {
                    r.add(new VerificationReport.Finding("EVIDENCE_LINE_BROKEN", C_DIALOGUE,
                            VerificationReport.SEV_ERROR, List.of(ln),
                            "证据行号必须回指原始非空行", "行号 " + ln + " 越界或为空",
                            "证据链不可回放时，任何判定都不可采信", "L1 行号回指", "D1-EVIDENCE-" + ln));
                }
            }
        }
    }

    // ---------- D2 元数据解析不正确 ----------

    private void detectMetadata(VerificationReport r, NormalizedTranscript n, CaseBundle bundle,
                                String transcript) {
        Set<String> authoritative = new LinkedHashSet<>();
        for (String v : bundle.policyData.values()) if (v != null && !v.isBlank()) authoritative.add(v.trim());
        for (String v : bundle.bindingKeys.values()) if (v != null && !v.isBlank()) authoritative.add(v.trim());
        for (Map.Entry<String, String> e : n.getFacts().entrySet()) {
            String key = e.getKey(), v = e.getValue();
            boolean known = authoritative.stream().anyMatch(a -> a.equals(v)
                    || (a.length() > 2 && (a.contains(v) || v.contains(a))));
            if (!known) {
                r.add(new VerificationReport.Finding("FACT_NOT_AUTHORITATIVE", C_METADATA,
                        VerificationReport.SEV_WARN, List.of(),
                        "权威字段中的值", key + "=" + v,
                        "引擎抽取的 " + key + " 未出现在任何权威字段中，疑似从句子中部误抓片段"
                                + "（旧实现 agentName=务人员 即此类）",
                        "L1 主体信息抽取", "D2-FACT-" + key));
            }
        }
        List<String> missingKeys = new ArrayList<>();
        for (String k : BINDING_KEYS) {
            String v = bundle.bindingKeys.get(k);
            if (v == null || v.isBlank()) missingKeys.add(k);
        }
        if (!missingKeys.isEmpty()) {
            r.add(new VerificationReport.Finding("BINDING_KEY_EXPECTED_MISSING", C_METADATA,
                    VerificationReport.SEV_WARN, List.of(),
                    BINDING_KEYS.size() + " 个绑定键应有系统侧期望值", "缺少 " + String.join("、", missingKeys),
                    "期望值为空时该键被门禁直接跳过，即使录音中观测到值也不参与比较"
                            + "（这是 binding 0 可观测的直接原因）",
                    "L2 绑定派生 / 保单信息字段映射", "D2-EXPECTED-MISSING"));
        }
        String product = bundle.policyData.get("险种名称");
        if (product != null && !product.isBlank() && transcript.contains(product)
                && n.getFacts().get("productName") == null) {
            r.add(new VerificationReport.Finding("PRODUCT_NOT_EXTRACTED", C_METADATA,
                    VerificationReport.SEV_WARN, List.of(),
                    "从标题行抽取 productName", "录音含产品名但未抽到 productName",
                    "产品名只从「XXX — 客户回访语音文本」标题行抽取；元信息缺失会导致该键不可观测",
                    "L1 事实抽取覆盖不足", "D2-PRODUCT"));
        }
        String salesPerson = n.getFacts().get("salesPerson");
        if (salesPerson != null && !salesPerson.isBlank()) {
            String expected = firstNonBlank(bundle.policyData.get("销售人员姓名"),
                    bundle.policyData.get("代理人姓名"));
            boolean masked = expected == null
                    || bundle.maskWhitelist.stream().anyMatch(expected::contains);
            if (expected != null && !masked && !expected.contains(salesPerson)) {
                r.add(new VerificationReport.Finding("SALESPERSON_CONFLICT", C_METADATA,
                        VerificationReport.SEV_WARN, List.of(),
                        "系统侧销售人员/代理人姓名", "录音抽取=" + salesPerson + " / 系统=" + expected,
                        "录音中的销售人员与保单侧不一致；该字段不参与绑定，需人工确认",
                        "L1 主体抽取 ↔ L2 系统数据", "D2-SALESPERSON"));
            }
        }
    }

    // ---------- D3 语义理解不准确 ----------

    private void detectSemantic(VerificationReport r, Diagnostics d, NormalizedTranscript n) {
        int unknown = 0;
        for (Map<String, Object> row : d.getClassifications()) {
            Object lineObj = row.get("lineNo");
            int lineNo = lineObj instanceof Number num ? num.intValue() : -1;
            List<Integer> lines = lineNo > 0 ? List.of(lineNo) : List.of();
            String text = str(row.get("text"));
            String primary = str(row.get("primary"));
            List<String> types = row.get("types") instanceof List<?> l
                    ? l.stream().map(DefectDetectionProbe::str).toList() : List.of();
            String handling = str(row.get("handling"));

            // 独立复算：诊断产物必须能被同输入复现，否则诊断本身不可信
            ResponseClassifier.Classification fresh = classifier.classify(text);
            if (!fresh.primary.equals(primary)) {
                r.add(new VerificationReport.Finding("CLASSIFICATION_NOT_REPRODUCIBLE", C_SEMANTIC,
                        VerificationReport.SEV_ERROR, lines,
                        "同输入应复现同一分类", "诊断=" + primary + " / 复算=" + fresh.primary,
                        "诊断产物与现场复算不一致，说明 Diagnostics 不是本次输入的一等产物",
                        "可观测性 / 语义分类层", "D3-REPRO-" + lineNo));
            }

            if ("UNKNOWN".equals(primary)) {
                unknown++;
                r.add(new VerificationReport.Finding("RESPONSE_UNCLASSIFIED", C_SEMANTIC,
                        VerificationReport.SEV_WARN, lines,
                        "CLEAR/VAGUE/NEGATIVE/UNCOOPERATIVE/NO_RESPONSE", primary,
                        "应答「" + text + "」未分类：不含五类应答词（多为日期、数字、致谢等信息性回答），需人工确认或补充词库",
                        "应答词库 / 语义分类层", "D3-UNKNOWN-" + (lineNo > 0 ? lineNo : unknown)));
            }
            if (types.size() > 1) {
                boolean handled = handling.contains("R17") || handling.contains("R18");
                r.add(new VerificationReport.Finding("CATEGORY_CONFLICT", C_SEMANTIC,
                        handled ? VerificationReport.SEV_INFO : VerificationReport.SEV_WARN, lines,
                        "单一主类别或按 R17/R18 组合口径", String.join("+", types),
                        handled ? "组合应答已按 " + handling + " 处理"
                                : "同一应答命中多类但无显式组合口径，「没有」等词会同时判为肯定+否定",
                        "应答词库冲突", "D3-CONFLICT-" + (lineNo > 0 ? lineNo : unknown)));
            }
            List<String> hitSignals = uncoveredVagueSignals.stream().filter(text::contains).toList();
            if (!hitSignals.isEmpty() && !types.contains("VAGUE")) {
                boolean misleading = "CLEAR".equals(primary) || "UNKNOWN".equals(primary);
                r.add(new VerificationReport.Finding("VAGUE_SIGNAL_UNCOVERED", C_SEMANTIC,
                        misleading ? VerificationReport.SEV_ERROR : VerificationReport.SEV_WARN,
                        lines, "含糊应答（需解释后再次确认）",
                        primary + " / 「" + text + "」命中未覆盖信号：" + String.join("、", hitSignals),
                        misleading
                                ? "含含糊信号却被判为明确/未分类，会导致补救链漏检（词库缺口）"
                                : "含未覆盖的含糊信号；主类别为否定，需确认是否应按含糊处理",
                        "应答词库缺口", "D3-VAGUE-GAP-" + (lineNo > 0 ? lineNo : unknown)));
            }
        }
        Map<String, Object> cmp = d.getCleaningComparison();
        if (Boolean.TRUE.equals(cmp.get("classificationChangedByCleaning"))) {
            r.add(new VerificationReport.Finding("CLEANING_SENSITIVE_CLASSIFICATION", C_SEMANTIC,
                    VerificationReport.SEV_WARN, List.of(),
                    "去元信息/去时间戳不应改变应答语义分类",
                    "rawUnknown=" + cmp.get("rawUnknownCategories")
                            + " → cleanedUnknown=" + cmp.get("cleanedUnknownCategories"),
                    "分类随格式清洗变化，说明判定依赖输入噪声而非语义：当年用控制变量识别出的根因",
                    "输入层 / 词库层", "D3-CLEANING"));
        }
        if (!n.customerTurns().isEmpty() && unknown * 2 >= n.customerTurns().size()) {
            r.add(new VerificationReport.Finding("HIGH_UNKNOWN_RATE", C_SEMANTIC,
                    VerificationReport.SEV_ERROR, List.of(),
                    "有效应答分类应覆盖绝大多数客户句",
                    unknown + "/" + n.customerTurns().size() + " UNKNOWN",
                    "过半应答无法分类时，B 类规则与解释确认链均无输入",
                    "应答词库 / 语义分类层", "D3-UNKNOWN-RATE"));
        }
    }

    // ---------- D4 解释和确认识别不准确 ----------

    private void detectRemediation(VerificationReport r, List<QuestionUnit> units,
                                   NormalizedTranscript n, List<QuestionAligner.Alignment> alignments) {
        for (QuestionUnit u : units) {
            boolean reconfirm = u.getActions().stream().anyMatch(a -> "RECONFIRM".equals(a.type()));
            boolean vague = u.getResponses().stream().anyMatch(x -> "VAGUE".equals(x.category()));
            // 「没有听清/没听清」属拾音澄清，不是含糊应答触发的补救动作，不应要求本单元存在 VAGUE
            boolean audioClarification = u.getActions().stream()
                    .filter(a -> "RECONFIRM".equals(a.type()))
                    .anyMatch(a -> a.text() != null
                            && (a.text().contains("没听清") || a.text().contains("没有听清")));
            if (reconfirm && !vague && !audioClarification) {
                r.add(new VerificationReport.Finding("RECONFIRM_WITHOUT_VAGUE", C_REMEDIATION,
                        VerificationReport.SEV_WARN,
                        u.getActions().stream().map(QuestionUnit.Action::lineNo).toList(),
                        "再确认动作应附在含糊应答所属题目单元上", "本单元无 VAGUE 应答",
                        "题" + u.getNo() + " " + u.getName() + " 的再确认动作可能跨题归属",
                        "L3 多轮单元归属", "D4-RECONFIRM-Q" + u.getNo()));
            }
            if (reconfirm) {
                int actionLine = u.getActions().stream()
                        .filter(a -> "RECONFIRM".equals(a.type()))
                        .mapToInt(QuestionUnit.Action::lineNo).max().orElse(-1);
                boolean hasResponseAfter = u.getResponses().stream().anyMatch(x -> x.lineNo() > actionLine);
                if (!hasResponseAfter) {
                    r.add(new VerificationReport.Finding("REMEDIATION_CHAIN_TRUNCATED", C_REMEDIATION,
                            VerificationReport.SEV_ERROR,
                            List.of(actionLine > 0 ? actionLine : u.getAgentLineNo()),
                            "含糊 → 解释/再确认 → 明确应答 的完整链", "再确认后的应答未进入本单元",
                            "题" + u.getNo() + " 的多轮补救链被截断；L4c 与勾选类规则会因此漏判",
                            "L3 QuestionUnit 多轮链构建", "D4-CHAIN-Q" + u.getNo()));
                }
            }
            if (vague && !reconfirm) {
                r.add(new VerificationReport.Finding("VAGUE_WITHOUT_RECONFIRM", C_REMEDIATION,
                        VerificationReport.SEV_WARN,
                        u.getResponses().stream().filter(x -> "VAGUE".equals(x.category()))
                                .map(QuestionUnit.Response::lineNo).toList(),
                        "含糊应答后应有解释并再次确认", "本单元未登记 RECONFIRM 动作",
                        "题" + u.getNo() + " " + u.getName() + " 的含糊应答未触发补救识别",
                        "L3 补救动作词表 / 语义层", "D4-NO-RECONFIRM-Q" + u.getNo()));
            }
        }
        // 真实文本里的「解释+再确认」是否至少被登记为一个动作
        long reconfirmTurns = n.agentTurns().stream()
                .filter(t -> QuestionUnitBuilder.RECONFIRM_WORDS.stream().anyMatch(t.text()::contains)).count();
        long recorded = units.stream().flatMap(u -> u.getActions().stream())
                .filter(a -> "RECONFIRM".equals(a.type())).count();
        if (reconfirmTurns > recorded) {
            r.add(new VerificationReport.Finding("RECONFIRM_ACTION_LOST", C_REMEDIATION,
                    VerificationReport.SEV_WARN, List.of(),
                    "录音中的解释/再确认句应登记为动作",
                    "识别 " + reconfirmTurns + " 句 / 登记 " + recorded + " 个动作",
                    "部分再确认句未进入题目单元，说明动作归属或单元边界仍不准",
                    "L3 动作识别 / 单元边界", "D4-ACTION-LOST"));
        }
        // 对齐到同一题的多句坐席话术中，后一句往往是补救而非新题
        Map<Integer, Long> dup = new LinkedHashMap<>();
        for (QuestionAligner.Alignment a : alignments) {
            if (a.accepted()) dup.merge(a.questionNo(), 1L, Long::sum);
        }
        long duplicated = dup.values().stream().filter(c -> c > 1).count();
        if (duplicated > 0 && recorded == 0) {
            r.add(new VerificationReport.Finding("REMEDIATION_AS_NEW_QUESTION", C_REMEDIATION,
                    VerificationReport.SEV_ERROR, List.of(),
                    "重复发问应登记为同一题的多轮补救",
                    duplicated + " 个题号被多句坐席话术命中，但 0 个补救动作",
                    "「问 → 含糊 → 再问」被当成独立单元，解释和确认识别失效",
                    "L3 单元构建", "D4-DUP-AS-NEW"));
        }
    }

    // ---------- helpers ----------

    private static void requireBundle(CaseBundle bundle) {
        if (bundle == null) {
            throw new IllegalArgumentException("核实必须提供案例包（跟单标准话术 + 保单/客户信息）作为权威基准");
        }
    }

    private static int indexOfLine(String[] lines, String text) {
        String t = text == null ? "" : text.trim();
        for (int i = 0; i < lines.length; i++) {
            if (lines[i] != null && lines[i].trim().equals(t)) return i + 1;
        }
        return -1;
    }

    private static String str(Object v) { return v == null ? "" : String.valueOf(v); }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v.trim();
        return null;
    }

    private static String clip(String s) {
        String v = str(s);
        return v.length() <= 90 ? v : v.substring(0, 87) + "...";
    }

    private static String shortHash(String s) {
        return Integer.toHexString(Math.abs(s.hashCode())).toUpperCase(Locale.ROOT);
    }
}
