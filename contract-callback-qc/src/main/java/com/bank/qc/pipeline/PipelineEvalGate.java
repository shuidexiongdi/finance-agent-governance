package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 阶段 3 规则级/判定层门禁：把「诊断能力变成发布门禁」。
 *
 * <p>硬约束：可采信证据必须可验证；L4c 语义证据必须带原始行号（防幻觉）；
 * 按规则与判定层切片统计误报/漏报，关键切片不被平均分补偿。</p>
 */
@Component
public class PipelineEvalGate {

    public record Slice(String key, int total, int verifiable, int violations, double accuracy) {}
    public record GateResult(boolean passed, List<String> violations, List<Slice> slices,
                             double precision, double recall, int acceptedEvidence) {}

    public GateResult evaluate(List<VerdictEvidence> evidence,
                               List<String> baselineRuleIds,
                               String semanticAlignerName) {
        List<String> violations = new ArrayList<>();
        List<Slice> slices = new ArrayList<>();
        Set<String> validLinesOrValues = new LinkedHashSet<>();

        for (VerdictEvidence e : evidence) {
            if (e.actionable() && !e.verifiable()) {
                violations.add("证据不可验证 rule=" + e.ruleId() + " layer=" + e.layer());
            }
            if (VerdictEvidence.LAYER_L4C.equals(e.layer()) && e.actionable()
                    && (e.lineNos() == null || e.lineNos().isEmpty())) {
                violations.add("L4c 语义证据缺原始行号（防幻觉硬约束）rule=" + e.ruleId());
            }
        }
        // 判定层切片
        Map<String, List<VerdictEvidence>> byLayer = new LinkedHashMap<>();
        for (VerdictEvidence e : evidence) byLayer.computeIfAbsent(e.layer(), k -> new ArrayList<>()).add(e);
        byLayer.forEach((layer, list) -> {
            long verifiable = list.stream().filter(VerdictEvidence::verifiable).count();
            long viol = list.stream().filter(VerdictEvidence::violation).count();
            double acc = list.isEmpty() ? 1.0 : (double) verifiable / list.size();
            slices.add(new Slice("layer:" + layer, list.size(), (int) verifiable, (int) viol, acc));
        });
        // 规则切片
        Map<String, List<VerdictEvidence>> byRule = new LinkedHashMap<>();
        for (VerdictEvidence e : evidence) byRule.computeIfAbsent(e.ruleId(), k -> new ArrayList<>()).add(e);
        byRule.forEach((rule, list) -> {
            long verifiable = list.stream().filter(VerdictEvidence::verifiable).count();
            slices.add(new Slice("rule:" + rule, list.size(), (int) verifiable,
                    (int) list.stream().filter(VerdictEvidence::violation).count(),
                    list.isEmpty() ? 1.0 : (double) verifiable / list.size()));
        });

        Set<String> predicted = byRule.entrySet().stream()
                .filter(en -> en.getValue().stream().anyMatch(VerdictEvidence::violation))
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        Set<String> expected = new LinkedHashSet<>(baselineRuleIds == null ? List.of() : baselineRuleIds);
        long tp = predicted.stream().filter(expected::contains).count();
        double precision = predicted.isEmpty() ? 1.0 : (double) tp / predicted.size();
        double recall = expected.isEmpty() ? 1.0 : (double) tp / expected.size();
        if (precision < 0.5 && !predicted.isEmpty()) violations.add("规则级精确率过低: " + precision);
        if (recall < 0.5 && !expected.isEmpty()) violations.add("规则级召回率过低: " + recall);

        int accepted = (int) evidence.stream().filter(e -> e.actionable() && e.verifiable()).count();
        return new GateResult(violations.isEmpty(), violations, slices, precision, recall, accepted);
    }

    public static Map<String, Object> snapshot(GateResult g, String semanticAlignerName) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("passed", g.passed());
        m.put("violations", g.violations());
        m.put("precision", g.precision());
        m.put("recall", g.recall());
        m.put("acceptedEvidence", g.acceptedEvidence());
        m.put("semanticAligner", semanticAlignerName);
        m.put("slices", g.slices().stream().map(s -> Map.<String, Object>of(
                "key", s.key(), "total", s.total(), "verifiable", s.verifiable(),
                "violations", s.violations(), "accuracy", s.accuracy())).toList());
        return m;
    }

    // ---------- 缺陷识别门禁：把「诊断能力」变成发布门禁 ----------

    /**
     * 缺陷识别门禁结果。
     *
     * <p>与判定门禁分离：判定门禁看证据是否可采信，缺陷门禁看「引擎看到的」是否正确。
     * 未修复的 BLOCKER/ERROR 级缺陷必须阻断灰度，不允许用平均分补偿。</p>
     */
    public record DefectGateResult(boolean passed, List<String> violations,
                                   Map<String, Integer> byClass, Map<String, Integer> bySeverity,
                                   int blocking, String maxSeverity,
                                   boolean identificationComplete) {}

    /** 出现未修复的 BLOCKER/ERROR 级缺陷、或识别过程未走完 6 步，即阻断。 */
    public DefectGateResult evaluateDefects(VerificationReport report) {
        List<String> violations = new ArrayList<>();
        if (report == null) {
            return new DefectGateResult(false, List.of("缺少核实报告，无法评估缺陷门禁"),
                    Map.of(), Map.of(), 0, "NONE", false);
        }
        if (!report.identificationComplete()) {
            violations.add("识别过程未工程化：trace 仅 " + report.trace().size()
                    + " 步，要求 " + VerificationReport.REQUIRED_TRACE_STEPS + " 步");
        }
        for (VerificationReport.Finding f : report.blockingFindings()) {
            violations.add("未修复缺陷 " + f.code() + " [" + f.defectClass() + "/" + f.severity()
                    + "] " + f.attribution() + "：" + f.detail());
        }
        return new DefectGateResult(violations.isEmpty(), violations,
                report.countByClass(), report.countBySeverity(),
                report.blockingFindings().size(), report.maxSeverity(),
                report.identificationComplete());
    }

    public static Map<String, Object> snapshot(DefectGateResult g) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("passed", g.passed());
        m.put("violations", g.violations());
        m.put("blocking", g.blocking());
        m.put("maxSeverity", g.maxSeverity());
        m.put("identificationComplete", g.identificationComplete());
        m.put("byClass", g.byClass());
        m.put("bySeverity", g.bySeverity());
        return m;
    }
}
