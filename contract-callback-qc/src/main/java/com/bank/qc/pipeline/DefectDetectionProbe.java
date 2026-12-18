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
        return report;
    }

    /** 把控制变量实验结果并入报告：期望不成立的变异即缺陷。 */
    public void applyMutations(VerificationReport report, List<ControlVariableLab.Outcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) return;
        for (ControlVariableLab.Outcome o : outcomes) {
            String base = ControlVariableLab.formatMetrics(o.baseline());
            String mutated = ControlVariableLab.formatMetrics(o.mutated());
            report.addTrace("3." + o.id(), "控制变量：" + o.name(),
                    "baseline[" + base + "] → mutated[" + mutated + "]",
                    (o.asExpected() ? "符合预期：" : "不符合预期：") + o.note());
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
    }

    /** 供页面与外部系统查看缺陷分类与探针口径。 */
    public Map<String, Object> classes() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemaVersion", VerificationReport.SCHEMA_VERSION);
        out.put("usage", "核实报告不产出质检 verdict；判定被门禁拒绝时仍产出核实报告");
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
        r.addTrace("1", "输入契约与规范化",
                "totalLines=" + n.getTotalLines() + ", turns=" + n.getTurns().size()
                        + ", metaLines=" + n.getMetaLines().size() + ", facts=" + n.getFacts(),
                "显式角色行 / 时间戳剥离 / 原始行号回指");
        r.addTrace("2", "复现引擎内部状态",
                "classifications=" + d.getClassifications().size()
                        + ", anchorHits=" + d.getAnchorHits().size()
                        + ", questionAlignment=" + d.getQuestionAlignment().size(),
                "Diagnostics 一等产物可见、可回放");
        Map<String, Object> cmp = d.getCleaningComparison();
        r.addTrace("3", "控制变量（原始 vs 去元信息/去时间戳）",
                "rawVerdict=" + cmp.get("rawVerdict") + " → cleanedVerdict=" + cmp.get("cleanedVerdict")
                        + ", rawUnknown=" + cmp.get("rawUnknownCategories")
                        + " → cleanedUnknown=" + cmp.get("cleanedUnknownCategories"),
                "分类随清洗变化=" + cmp.get("classificationChangedByCleaning")
                        + "，结论随清洗变化=" + cmp.get("verdictChangedByCleaning")
                        + "（完整算子集见 ControlVariableLab）");
        long accepted = alignments.stream().filter(QuestionAligner.Alignment::accepted).count();
        r.addTrace("4", "交叉验证（题目对齐 / 双轨对照）",
                "agentTurns=" + n.agentTurns().size() + ", acceptedAlignment=" + accepted
                        + ", standardQuestions=" + rendered.questions().size(),
                "对齐率=" + String.format(Locale.ROOT, "%.2f",
                        n.agentTurns().isEmpty() ? 0.0 : (double) accepted / n.agentTurns().size()));
        r.addTrace("5", "判定责任矩阵",
                "ruleMetadataVersion=" + metadata.getVersion() + ", rules=" + metadata.all().size(),
                "按 layer/judgeMode/requiredData 归属，缺口显式登记而非 LLM 补全");
        r.addTrace("6", "权威基准反查",
                "caseId=" + b.caseId + ", policyFields=" + b.policyData.size()
                        + ", questions=" + b.standardQuestions.size(),
                "binding=" + binding.decision() + "；" + binding.reason());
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
