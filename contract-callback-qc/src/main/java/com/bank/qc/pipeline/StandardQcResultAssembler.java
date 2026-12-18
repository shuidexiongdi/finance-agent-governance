package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 标准化质检结果装配器（对外契约 qc-result/1.0）。
 *
 * <p>与页面快照的区别：给出逐规则状态（VIOLATION / MANUAL / PASSED / NOT_EVALUATED）、
 * 判定层与判定方式、证据行号、系统值/实际值、绑定校验明细、数据缺口与口径冲突，
 * 使外部系统无需理解内部管线结构即可复核结论。</p>
 *
 * <p>口径纪律：未判定不等于通过。绑定被拒绝时全部规则为 NOT_EVALUATED；
 * 诊断模式只跑 L4a，其余层标记为未运行；L4c 无证据只表示基线未命中，confidence=BASELINE。</p>
 */
@Component
public class StandardQcResultAssembler {

    public static final String SCHEMA_VERSION = "qc-result/1.0";

    private final RuleJudgeMetadata metadata;

    public StandardQcResultAssembler(RuleJudgeMetadata metadata) {
        this.metadata = metadata;
    }

    public Map<String, Object> assemble(QcPipeline.PipelineOutcome o, CaseBundle bundle,
                                        List<String> warnings) {
        Map<String, Object> parsing = o.diagnostics().getParsing();
        String runMode = String.valueOf(parsing.getOrDefault("runMode", "STRICT"));
        boolean diagnostic = "DIAGNOSTIC".equalsIgnoreCase(runMode);
        Set<String> layersRun = new LinkedHashSet<>();
        if (o.judged()) {
            layersRun.add(VerdictEvidence.LAYER_L4A);
            if (!diagnostic) {
                layersRun.add(VerdictEvidence.LAYER_L4B);
                layersRun.add(VerdictEvidence.LAYER_L4C);
                layersRun.add(VerdictEvidence.LAYER_MANUAL);
            }
        }

        Map<String, List<VerdictEvidence>> byRule = new LinkedHashMap<>();
        for (VerdictEvidence e : o.allEvidence()) {
            byRule.computeIfAbsent(e.ruleId(), k -> new ArrayList<>()).add(e);
        }

        List<Map<String, Object>> ruleResults = new ArrayList<>();
        int violationCount = 0;
        int manualCount = 0;
        int passedCount = 0;
        int notEvaluatedCount = 0;
        for (RuleJudgeMetadata.Entry entry : metadata.all()) {
            List<VerdictEvidence> evidences = byRule.getOrDefault(entry.id, List.of());
            String status;
            String confidence;
            String basis = null;
            String reason = null;
            List<Integer> lineNos = List.of();
            String systemValue = null;
            String actualValue = null;
            VerdictEvidence violation = evidences.stream()
                    .filter(e -> e.violation() && e.verifiable()).findFirst().orElse(null);
            VerdictEvidence manual = evidences.stream().filter(e -> !e.actionable()).findFirst().orElse(null);
            if (violation != null) {
                status = "VIOLATION";
                confidence = "DETERMINISTIC";
                basis = violation.basis();
                reason = violation.reason();
                lineNos = violation.lineNos() == null ? List.of() : violation.lineNos();
                systemValue = violation.systemValue();
                actualValue = violation.actualValue();
                violationCount++;
            } else if (manual != null) {
                status = "MANUAL";
                confidence = "N/A";
                reason = manual.reason();
                basis = manual.basis();
                manualCount++;
            } else if (layersRun.contains(entry.layer)) {
                status = "PASSED";
                confidence = VerdictEvidence.LAYER_L4A.equals(entry.layer) ? "DETERMINISTIC" : "BASELINE";
                basis = VerdictEvidence.LAYER_L4A.equals(entry.layer)
                        ? "确定性红线门禁全量扫描，未命中禁用话术"
                        : "该层已运行但未产出违规证据（基线覆盖有限，不等于人工确认通过）";
                passedCount++;
            } else {
                status = "NOT_EVALUATED";
                confidence = "N/A";
                basis = o.judged() ? "该判定层本次未运行（诊断模式仅执行 L4a）" : "案例绑定失败，未运行任何判定层";
                notEvaluatedCount++;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ruleId", entry.id);
            row.put("layer", entry.layer);
            row.put("judgeMode", entry.judgeMode);
            row.put("llmAllowed", entry.llmAllowed);
            row.put("status", status);
            row.put("confidence", confidence);
            row.put("basis", basis);
            row.put("reason", reason);
            row.put("lineNos", lineNos);
            row.put("systemValue", systemValue);
            row.put("actualValue", actualValue);
            row.put("requiredData", entry.requiredData);
            ruleResults.add(row);
        }

        List<Map<String, Object>> violations = new ArrayList<>();
        for (VerdictEvidence e : o.violations()) {
            Map<String, Object> row = new LinkedHashMap<>(e.snapshot());
            row.put("deduction", 30);
            violations.add(row);
        }
        List<Map<String, Object>> manualItems = new ArrayList<>();
        for (VerdictEvidence e : o.manualItems()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ruleId", e.ruleId());
            row.put("layer", e.layer());
            row.put("judgeMode", e.judgeMode());
            row.put("reason", e.reason());
            manualItems.add(row);
        }

        Map<String, Object> binding = new LinkedHashMap<>();
        binding.put("decision", o.binding().decision());
        binding.put("accepted", o.binding().accepted());
        binding.put("verified", o.binding().verified());
        binding.put("reason", o.binding().reason());
        binding.put("matched", o.binding().matched());
        binding.put("mismatches", o.binding().mismatches());
        binding.put("unobservable", o.binding().unobservable());
        binding.put("whitelisted", o.binding().whitelisted());
        binding.put("manualConflicts", o.binding().manualConflicts());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemaVersion", SCHEMA_VERSION);
        out.put("generatedAt", Instant.now().toString());
        out.put("verdict", o.verdict());
        out.put("riskLevel", o.riskLevel());
        out.put("deduction", o.deduction());
        out.put("reason", o.reason());
        out.put("judged", o.judged());
        out.put("mode", runMode);
        out.put("bindingPolicy", parsing.getOrDefault("bindingPolicy", "ENFORCE"));
        out.put("bindingVerified", o.binding().verified());
        out.put("resultGrade", parsing.getOrDefault("resultGrade", "NON_COMPLIANCE"));
        out.put("boundCaseId", bundle == null ? o.binding().caseId() : bundle.caseId);
        out.put("bundleFingerprint", o.bundleFingerprint());
        out.put("semanticAligner", o.semanticAligner());
        out.put("llmBacked", o.llmBacked());
        out.put("binding", binding);
        out.put("counts", Map.of("violations", violationCount, "manual", manualCount,
                "passed", passedCount, "notEvaluated", notEvaluatedCount,
                "rules", ruleResults.size()));
        out.put("violations", violations);
        out.put("manualItems", manualItems);
        out.put("ruleResults", ruleResults);
        out.put("questionUnits", o.units().stream().map(QuestionUnit::snapshot).toList());
        out.put("dataGaps", bundle == null ? List.of() : bundle.dataGaps);
        out.put("qualityConflicts", bundle == null ? List.of() : bundle.qualityConflicts.stream()
                .map(c -> Map.<String, Object>of("id", String.valueOf(c.id), "field", String.valueOf(c.field),
                        "resolution", String.valueOf(c.resolution), "note", String.valueOf(c.note)))
                .toList());
        out.put("gate", PipelineEvalGate.snapshot(o.gateResult(), o.semanticAligner()));
        out.put("diffs", o.diffs().stream().map(x -> Map.<String, Object>of(
                "layer", x.layer(), "ruleId", x.ruleId(), "attribution", x.attribution())).toList());
        out.put("warnings", warnings == null ? List.of() : warnings);
        return out;
    }
}
