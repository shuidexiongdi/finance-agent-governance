package com.bank.qc.pipeline;

import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.qc.engine.QcRuleEngine;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 对照式质检判定管线（Diagnosis-Driven Pipeline）主编排：L1→L2→L3→L4a/b/c→L5。
 *
 * <p>与旧管线最大的不同：判定单元是 QuestionUnit 而不是文本行；
 * 系统事实只从 CaseBundle 取；LLM 只在语义对齐层、强制引用证据行号；
 * 案例绑定失败 fail-closed，不跨单判定；差异归因与门禁是常驻产物而非一次性报告。</p>
 */
@Component
public class QcPipeline {

    /** 同一违规事实族：避免 R12/R17/R20 三重叠加。 */
    private static final Map<String, String> FACT_FAMILY = Map.of(
            "R12", "RESPONSE_CONFLICT", "R17", "RESPONSE_CONFLICT", "R20", "RESPONSE_CONFLICT",
            "R13", "RESPONSE_CONFLICT", "R14", "RESPONSE_CONFLICT", "R18", "RESPONSE_CONFLICT",
            "R23", "CASH_VALUE", "R24", "NO_IMPACT", "FORBIDDEN_PHRASE", "FORBIDDEN");

    private final TranscriptNormalizer normalizer;
    private final CaseBindingGate bindingGate;
    private final CaseBundleLoader loader;
    private final QuestionUnitBuilder unitBuilder;
    private final QcRuleEngine l4a;
    private final L4bSystemDataChecker l4b;
    private final SemanticAligner l4c;
    private final EngineInspector inspector;
    private final DiffAttributor attributor;
    private final PipelineEvalGate gate;
    private final RuleJudgeMetadata metadata;
    private final CaseBundleRegistry registry;

    @org.springframework.beans.factory.annotation.Autowired
    public QcPipeline(TranscriptNormalizer normalizer, CaseBindingGate bindingGate,
                      CaseBundleLoader loader, QuestionUnitBuilder unitBuilder,
                      QcRuleEngine l4a, L4bSystemDataChecker l4b, SemanticAligner l4c,
                      EngineInspector inspector, DiffAttributor attributor,
                      PipelineEvalGate gate, RuleJudgeMetadata metadata,
                      CaseBundleRegistry registry) {
        this.normalizer = normalizer;
        this.bindingGate = bindingGate;
        this.loader = loader;
        this.unitBuilder = unitBuilder;
        this.l4a = l4a;
        this.l4b = l4b;
        this.l4c = l4c;
        this.inspector = inspector;
        this.attributor = attributor;
        this.gate = gate;
        this.metadata = metadata;
        this.registry = registry;
    }

    /** 兼容旧构造：无注册表时退化为内置单案例。 */
    public QcPipeline(TranscriptNormalizer normalizer, CaseBindingGate bindingGate,
                      CaseBundleLoader loader, QuestionUnitBuilder unitBuilder,
                      QcRuleEngine l4a, L4bSystemDataChecker l4b, SemanticAligner l4c,
                      EngineInspector inspector, DiffAttributor attributor,
                      PipelineEvalGate gate, RuleJudgeMetadata metadata) {
        this(normalizer, bindingGate, loader, unitBuilder, l4a, l4b, l4c,
                inspector, attributor, gate, metadata, null);
    }

    private CaseBundle fallbackBundle() {
        if (registry != null && !registry.all().isEmpty()) return registry.all().get(0);
        return loader.get();
    }

    /**
     * 运行选项：判定模式 / 案例 / 绑定策略。
     *
     * <p>bindingPolicy：
     * ENFORCE（默认，绑定不通过即拒绝或降级诊断）、
     * LENIENT（绑定不通过仍做全层判定，但禁止给出 PASS）、
     * SKIP（调用方断言同案例，不做机器校验，结果不得作为合规结论）。</p>
     */
    public record RunOptions(String mode, String caseId, CaseBundle bundle, String bindingPolicy) {

        public static final String POLICY_ENFORCE = "ENFORCE";
        public static final String POLICY_LENIENT = "LENIENT";
        public static final String POLICY_SKIP = "SKIP";

        public static RunOptions of(String mode, String caseId) {
            return new RunOptions(mode, caseId, null, POLICY_ENFORCE);
        }

        /** 调用方自带案例数据（自建案例 / 外部系统送审）。 */
        public static RunOptions withBundle(CaseBundle bundle, String mode, String bindingPolicy) {
            return new RunOptions(mode, bundle == null ? null : bundle.caseId, bundle, bindingPolicy);
        }

        public String normalizedPolicy() {
            if (bindingPolicy == null || bindingPolicy.isBlank()) return POLICY_ENFORCE;
            String p = bindingPolicy.trim().toUpperCase(java.util.Locale.ROOT);
            return switch (p) {
                case POLICY_LENIENT, POLICY_SKIP -> p;
                default -> POLICY_ENFORCE;
            };
        }
    }

    public PipelineOutcome run(String transcript, SkillRuleSpec spec,
                               String baselineVerdict, List<String> baselineRuleIds) {
        return run(transcript, spec, baselineVerdict, baselineRuleIds, RunOptions.of("strict", null));
    }

    /** 指定案例与模式的运行入口：mode=strict 绑定失败即拒绝；mode=diagnostic 降级为红线诊断。 */
    public PipelineOutcome run(String transcript, SkillRuleSpec spec,
                               String baselineVerdict, List<String> baselineRuleIds,
                               String mode, String caseId) {
        return run(transcript, spec, baselineVerdict, baselineRuleIds, RunOptions.of(mode, caseId));
    }

    public PipelineOutcome run(String transcript, SkillRuleSpec spec,
                               String baselineVerdict, List<String> baselineRuleIds,
                               RunOptions options) {
        RunOptions o = options == null ? RunOptions.of("strict", null) : options;
        CaseBundle bundle = o.bundle();
        if (bundle == null) {
            if (o.caseId() != null && !o.caseId().isBlank()) {
                bundle = registry == null ? null : registry.get(o.caseId());
                if (bundle == null) {
                    throw new IllegalArgumentException("未注册的案例包 caseId=" + o.caseId());
                }
            } else {
                bundle = registry == null ? null
                        : registry.bestMatch(normalizer.normalize(transcript), bindingGate);
            }
        }
        return runInternal(transcript, spec, baselineVerdict, baselineRuleIds,
                o.mode(), bundle, o.normalizedPolicy());
    }

    private PipelineOutcome runInternal(String transcript, SkillRuleSpec spec,
                                        String baselineVerdict, List<String> baselineRuleIds,
                                        String mode, CaseBundle caseBundle, String bindingPolicy) {
        NormalizedTranscript n = normalizer.normalize(transcript);
        CaseBundle bundle = caseBundle == null ? fallbackBundle() : caseBundle;
        // P0：诊断、题目单元与系统数据核对都必须使用本次选中的案例包。
        Diagnostics d = inspector.inspect(n, transcript, bundle);
        boolean diagnostic = "DIAGNOSTIC".equalsIgnoreCase(mode) || "diagnostic".equalsIgnoreCase(mode);
        BindingResult binding = bindingGate.check(n, bundle);
        List<QuestionUnit> units = unitBuilder.build(n, d, bundle);
        d.getParsing().put("ruleMetadataVersion", metadata.getVersion());
        d.getParsing().put("semanticAligner", l4c.name());
        d.getParsing().put("runMode", diagnostic ? "DIAGNOSTIC" : "STRICT");
        d.getParsing().put("boundCaseId", bundle.caseId);
        d.getParsing().put("bindingPolicy", bindingPolicy);

        if (RunOptions.POLICY_SKIP.equals(bindingPolicy)) {
            binding = binding.asCallerAsserted(
                    "调用方断言为同案例数据（bindingPolicy=SKIP，未做机器绑定校验），结果不得作为合规结论"
                            + (binding.mismatches().isEmpty() ? ""
                            : "；机器校验仍发现不一致：" + String.join("；", binding.mismatches())));
        } else if (!binding.accepted()) {
            if (diagnostic) {
                // 诊断模式：只用不依赖系统数据的 L4a 红线层；L4b/L4c 全部转人工，
                // 不冒充 PASS，也不把未判定的规则计入「满足规则」。
                List<VerdictEvidence> redlines = l4a.gate(n, units,
                        spec == null ? QcRuleEngine.defaultSpec() : spec);
                return diagnosticOutcome(binding, units, d, redlines, bundle.fingerprint(),
                        baselineVerdict, baselineRuleIds);
            }
            if (!RunOptions.POLICY_LENIENT.equals(bindingPolicy)) {
                // fail-closed：不运行任何判定层，避免用另一张单的数据校验当前录音；
                // 但仍把绑定失败固化为差异归因与回归用例，供发布门禁逐例回归。
                List<Diagnostics.Diff> diffs = attributor.attribute(d, "CASE_MISMATCH",
                        baselineVerdict == null ? "CASE_MISMATCH" : baselineVerdict,
                        List.of(), baselineRuleIds == null ? List.of() : baselineRuleIds);
                return PipelineOutcome.rejected(binding, units, d, diffs, bundle.fingerprint());
            }
            // LENIENT：继续全层判定，但绑定未通过时禁止给出 PASS（见下方 verdict 计算）。
        }

        List<VerdictEvidence> all = new ArrayList<>();
        all.addAll(l4a.gate(n, units, spec == null ? QcRuleEngine.defaultSpec() : spec));
        all.addAll(l4b.check(n, units, bundle));
        all.addAll(l4c.align(n, units));

        // 违规事实去重：同一证据行 + 同一事实族只计一次
        Map<String, VerdictEvidence> violations = new LinkedHashMap<>();
        for (VerdictEvidence e : all) {
            if (!e.violation() || !e.verifiable()) continue;
            String key = String.valueOf(e.lineNos()) + "|" + FACT_FAMILY.getOrDefault(e.ruleId(), e.ruleId());
            violations.putIfAbsent(key, e);
        }
        List<VerdictEvidence> manual = all.stream().filter(e -> !e.actionable()).toList();
        int deduction = violations.size() * 30;
        boolean bindingVerified = binding.verified();
        String verdict;
        String risk;
        String reason;
        if (!violations.isEmpty()) {
            verdict = "FAIL";
            risk = "HIGH";
            reason = "命中 " + violations.size() + " 个去重违规事实，合计扣 " + deduction + " 分";
        } else if (!manual.isEmpty()) {
            verdict = "MANUAL_REVIEW";
            risk = "MEDIUM";
            reason = "红线/系统数据/语义层均无自动违规；" + manual.size()
                    + " 项权威数据缺口转人工确认（不计入满足规则）";
        } else if (!bindingVerified) {
            // 绑定未通过机器校验（LENIENT/SKIP）：全层无违规也不给 PASS，避免「未校验=已通过」。
            verdict = "MANUAL_REVIEW";
            risk = "MEDIUM";
            reason = "全层判定无自动违规，但案例绑定未通过机器校验（" + binding.decision()
                    + "），禁止给出 PASS，需人工确认同案例后再判";
        } else {
            verdict = "PASS";
            risk = "LOW";
            reason = "红线/系统数据/语义层均无自动违规，且案例绑定校验通过";
        }
        d.getParsing().put("bindingVerified", bindingVerified);
        d.getParsing().put("resultGrade",
                bindingVerified && !diagnostic ? "COMPLIANCE" : "NON_COMPLIANCE");

        for (VerdictEvidence e : all) d.getEvidence().add(e.snapshot());
        for (VerdictEvidence e : manual) d.getGapNotes().add("人工项 " + e.ruleId() + "：" + e.reason());
        d.getParsing().put("questionUnits", units.stream().map(QuestionUnit::snapshot).toList());

        PipelineEvalGate.GateResult gateResult = gate.evaluate(all, baselineRuleIds, l4c.name());
        List<Diagnostics.Diff> diffs = attributor.attribute(d, verdict,
                baselineVerdict == null ? verdict : baselineVerdict,
                violations.values().stream().map(VerdictEvidence::ruleId).distinct().toList(),
                baselineRuleIds == null ? List.of() : baselineRuleIds);

        return new PipelineOutcome(verdict, risk, deduction, reason, true, binding,
                List.copyOf(violations.values()), manual, all, units, d, gateResult, diffs,
                l4c.name(), l4c.llmBacked(), bundle.fingerprint());
    }

    /**
     * 诊断结果：红线事实照常判定，其他 24 条规则显式转人工并说明原因。
     * verdict 只取 FAIL（确有确定性红线）或 MANUAL_REVIEW（无红线但缺权威数据），
     * 绝不返回 PASS，避免用「未判定」冒充「已通过」。
     */
    private PipelineOutcome diagnosticOutcome(BindingResult binding, List<QuestionUnit> units,
                                               Diagnostics d, List<VerdictEvidence> redlines,
                                               String fingerprint, String baselineVerdict,
                                               List<String> baselineRuleIds) {
        List<VerdictEvidence> manual = new ArrayList<>();
        Set<String> redlineIds = new LinkedHashSet<>();
        for (VerdictEvidence e : redlines) {
            redlineIds.add(e.ruleId());
            d.getEvidence().add(e.snapshot());
        }
        for (RuleJudgeMetadata.Entry e : metadata.all()) {
            if (redlineIds.contains(e.id)) continue;
            VerdictEvidence m = new VerdictEvidence(e.id, VerdictEvidence.MODE_MANUAL,
                    VerdictEvidence.LAYER_MANUAL,
                    "案例未绑定，权威数据/语义规则未判定：" + e.reason,
                    List.of(), null, "无权威数据，不自动判定", false, false,
                    "诊断模式：该规则需要同案例系统数据，不得由 LLM 或词表推断");
            manual.add(m);
            d.getGapNotes().add("未判定 " + e.id + "：" + e.reason);
        }
        String verdict = redlines.isEmpty() ? "MANUAL_REVIEW" : "FAIL";
        String risk = redlines.isEmpty() ? "MEDIUM" : "HIGH";
        int deduction = redlines.size() * 30;
        String reason = "诊断模式（案例未绑定，非合规结论）：仅执行 L4a 确定性红线 "
                + redlines.size() + " 项命中；其余 " + manual.size()
                + " 条规则转人工，不构成 PASS 判定。绑定不一致：" + String.join("；", binding.mismatches());
        d.getParsing().put("questionUnits", units.stream().map(QuestionUnit::snapshot).toList());
        d.getParsing().put("diagnostic", true);
        d.getParsing().put("bindingVerified", false);
        d.getParsing().put("resultGrade", "NON_COMPLIANCE");
        List<Diagnostics.Diff> diffs = attributor.attribute(d, verdict,
                baselineVerdict == null ? verdict : baselineVerdict,
                redlines.stream().map(VerdictEvidence::ruleId).distinct().toList(),
                baselineRuleIds == null ? List.of() : baselineRuleIds);
        PipelineEvalGate.GateResult gr = new PipelineEvalGate.GateResult(
                true, List.of(), List.of(), 1.0, 1.0, 0);
        List<VerdictEvidence> allEvidence = new ArrayList<>(redlines);
        allEvidence.addAll(manual);
        return new PipelineOutcome(verdict, risk, deduction, reason, true, binding,
                List.copyOf(redlines), List.copyOf(manual), allEvidence,
                units, d, gr, diffs, "DIAGNOSTIC_ONLY", false, fingerprint);
    }

    public record PipelineOutcome(
            String verdict, String riskLevel, int deduction, String reason, boolean judged,
            BindingResult binding,
            List<VerdictEvidence> violations,
            List<VerdictEvidence> manualItems,
            List<VerdictEvidence> allEvidence,
            List<QuestionUnit> units,
            Diagnostics diagnostics,
            PipelineEvalGate.GateResult gateResult,
            List<Diagnostics.Diff> diffs,
            String semanticAligner, boolean llmBacked, String bundleFingerprint) {

        public static PipelineOutcome rejected(BindingResult binding, List<QuestionUnit> units,
                                                Diagnostics d, List<Diagnostics.Diff> diffs,
                                                String fingerprint) {
            d.getParsing().put("bindingVerified", false);
            d.getParsing().put("resultGrade", "NON_COMPLIANCE");
            return new PipelineOutcome("CASE_MISMATCH", "HIGH", 0, binding.reason(), false,
                    binding, List.of(), List.of(), List.of(), units, d,
                    // 绑定拒绝是正确行为，不产生判定证据，门禁本身不判失败
                    new PipelineEvalGate.GateResult(true, List.of(),
                            List.of(), 1.0, 1.0, 0),
                    diffs, "N/A", false, fingerprint);
        }

        public Map<String, Object> snapshot() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("verdict", verdict);
            m.put("riskLevel", riskLevel);
            m.put("deduction", deduction);
            m.put("reason", reason);
            m.put("judged", judged);
            m.put("semanticAligner", semanticAligner);
            m.put("llmBacked", llmBacked);
            m.put("bundleFingerprint", bundleFingerprint);
            Map<String, Object> parsing = diagnostics.getParsing();
            m.put("mode", parsing.getOrDefault("runMode", "STRICT"));
            m.put("bindingPolicy", parsing.getOrDefault("bindingPolicy", "ENFORCE"));
            m.put("bindingVerified", parsing.getOrDefault("bindingVerified", false));
            m.put("resultGrade", parsing.getOrDefault("resultGrade", "NON_COMPLIANCE"));
            m.put("boundCaseId", parsing.getOrDefault("boundCaseId", binding.caseId()));
            m.put("binding", Map.of("decision", binding.decision(), "accepted", binding.accepted(),
                    "verified", binding.verified(),
                    "mismatches", binding.mismatches(), "matched", binding.matched(),
                    "unobservable", binding.unobservable(),
                    "manualConflicts", binding.manualConflicts()));
            m.put("violations", violations.stream().map(VerdictEvidence::snapshot).toList());
            m.put("manualItems", manualItems.stream().map(e -> Map.<String, Object>of(
                    "ruleId", e.ruleId(), "reason", e.reason())).toList());
            m.put("evidenceCount", allEvidence.size());
            m.put("questionUnits", units.stream().map(QuestionUnit::snapshot).toList());
            m.put("gate", PipelineEvalGate.snapshot(gateResult, semanticAligner));
            m.put("diffs", diffs.stream().map(x -> Map.<String, Object>of(
                    "layer", x.layer(), "ruleId", x.ruleId(), "attribution", x.attribution())).toList());
            m.put("diagnostics", diagnostics.snapshot());
            return m;
        }
    }
}
