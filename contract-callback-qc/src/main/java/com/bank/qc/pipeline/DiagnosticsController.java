package com.bank.qc.pipeline;

import com.bank.agent.governance.eval.EvalSet;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.model.QcResult;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 阶段 1：诊断可观测性 / 双轨对照 / 回归集生成接口。 */
@RestController
@RequestMapping("/api/qc")
public class DiagnosticsController {

    private final EngineInspector inspector;
    private final DiffAttributor attributor;
    private final RegressionCaseGenerator regression;
    private final QcRuleEngine legacyEngine;
    private final CaseBundleLoader loader;

    public DiagnosticsController(EngineInspector inspector, DiffAttributor attributor,
                                 RegressionCaseGenerator regression, QcRuleEngine legacyEngine,
                                 CaseBundleLoader loader) {
        this.inspector = inspector;
        this.attributor = attributor;
        this.regression = regression;
        this.legacyEngine = legacyEngine;
        this.loader = loader;
    }

    public record DiagnosticsRequest(String transcript) {}

    @PostMapping("/diagnostics")
    public ResponseEntity<Map<String, Object>> diagnostics(@RequestBody DiagnosticsRequest req) {
        return ResponseEntity.ok(inspector.inspect(req.transcript() == null ? "" : req.transcript()).snapshot());
    }

    @GetMapping("/case-bundle")
    public Map<String, Object> caseBundle() {
        CaseBundle b = loader.get();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("caseId", b.caseId);
        m.put("version", b.version);
        m.put("fingerprint", b.fingerprint());
        m.put("bindingKeys", b.bindingKeys);
        m.put("templateValues", b.templateValues);
        m.put("questionCount", b.standardQuestions.size());
        m.put("questions", b.standardQuestions.stream().map(q -> Map.<String, Object>of(
                "no", q.no, "name", q.name, "abnormal", q.abnormal,
                "template", q.template, "checked", q.checked == null ? "" : q.checked,
                "placeholderKeys", q.placeholderKeys)).toList());
        m.put("policyFields", b.policyData.size());
        m.put("maskWhitelist", b.maskWhitelist);
        m.put("qualityConflicts", b.qualityConflicts.stream().map(c -> Map.<String, Object>of(
                "id", c.id, "field", c.field, "resolution", c.resolution, "note", c.note)).toList());
        m.put("dataGaps", b.dataGaps);
        m.put("crossHints", b.crossHints);
        return m;
    }

    public record CompareRequest(String transcript, String baselineVerdict, List<String> baselineHits) {}

    @PostMapping("/compare")
    public Map<String, Object> compare(@RequestBody CompareRequest req) {
        String transcript = req.transcript() == null ? "" : req.transcript();
        String baseline = req.baselineVerdict() == null ? "PASS" : req.baselineVerdict();
        Diagnostics d = inspector.inspect(transcript);
        QcResult engine = legacyEngine.inspect(transcript);
        List<String> engineHits = new ArrayList<>();
        for (QcResult.Issue i : engine.getIssues()) {
            if (i.getCode() != null && !i.getCode().endsWith("_REVIEW") && !engineHits.contains(i.getCode())) {
                engineHits.add(i.getCode());
            }
        }
        List<Diagnostics.Diff> diffs = attributor.attribute(d, engine.getVerdict(), baseline,
                engineHits, req.baselineHits() == null ? List.of() : req.baselineHits());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("engineVerdict", engine.getVerdict());
        out.put("baselineVerdict", baseline);
        out.put("engineHits", engineHits);
        out.put("diffCount", diffs.size());
        out.put("suggestedCases", d.getSuggestedCases());
        out.put("diffs", diffs.stream().map(x -> Map.<String, Object>of(
                "layer", x.layer(), "ruleId", x.ruleId(), "attribution", x.attribution())).toList());
        out.put("diagnostics", d.snapshot());
        return out;
    }

    public record RegressionRequest(String transcript, String version) {}

    @PostMapping("/eval/regression")
    public Map<String, Object> regression(@RequestBody RegressionRequest req) {
        String transcript = req.transcript() == null ? "" : req.transcript();
        String version = req.version() == null || req.version().isBlank() ? "v1" : req.version();
        Diagnostics d = inspector.inspect(transcript);
        EvalSet set = regression.generate(version, d, transcript, "PASS");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", set.getName());
        out.put("version", set.getVersion());
        out.put("fingerprint", set.getFingerprint());
        out.put("caseCount", set.getCases().size());
        out.put("status", set.getStatus());
        return out;
    }
}
