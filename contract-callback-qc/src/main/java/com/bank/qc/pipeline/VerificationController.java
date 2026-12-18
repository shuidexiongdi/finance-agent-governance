package com.bank.qc.pipeline;

import com.bank.agent.governance.eval.EvalSet;
import com.bank.qc.engine.QcRuleCatalog;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 识别过程核实接口：把「我如何识别出工程缺陷」变成可调用的工程能力。
 *
 * <p>与质检接口的根本区别：本接口<strong>永不产出 verdict</strong>。
 * 它只回答一个问题——「引擎看到的是否正确」，并给出证据行号、权威期望值、
 * 引擎观测值、差异归属与回归用例建议。判定被门禁拒绝时，核实报告照常产出。</p>
 *
 * <p>权威基准只能是调用方提供的该单数据（跟单标准话术 + 保单/客户信息），
 * 或注册表中的案例包；不允许用另一张单的数据核实当前录音。</p>
 */
@RestController
@RequestMapping("/api/qc/verify")
public class VerificationController {

    private final DefectDetectionProbe probe;
    private final ControlVariableLab lab;
    private final PipelineEvalGate gate;
    private final RegressionCaseGenerator regression;
    private final AdHocCaseBundleFactory factory;
    private final CaseBundleRegistry registry;
    private final CaseBundleLoader loader;
    private final TranscriptNormalizer normalizer;
    private final CaseBindingGate bindingGate;
    private final QcRuleCatalog ruleCatalog;

    public VerificationController(DefectDetectionProbe probe, ControlVariableLab lab,
                                  PipelineEvalGate gate, RegressionCaseGenerator regression,
                                  AdHocCaseBundleFactory factory, CaseBundleRegistry registry,
                                  CaseBundleLoader loader, TranscriptNormalizer normalizer,
                                  CaseBindingGate bindingGate, QcRuleCatalog ruleCatalog) {
        this.probe = probe;
        this.lab = lab;
        this.gate = gate;
        this.regression = regression;
        this.factory = factory;
        this.registry = registry;
        this.loader = loader;
        this.normalizer = normalizer;
        this.bindingGate = bindingGate;
        this.ruleCatalog = ruleCatalog;
    }

    public record VerifyRequest(String transcript, AdHocCaseInput caseData, String caseId,
                                Boolean includeMutations) {}

    @PostMapping
    public ResponseEntity<Map<String, Object>> verify(@RequestBody VerifyRequest req) {
        if (req == null || req.transcript() == null || req.transcript().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "transcript 不能为空"));
        }
        try {
            Resolved resolved = resolve(req.caseData(), req.caseId(), req.transcript());
            VerificationReport report = probe.verify(req.transcript(), resolved.bundle());
            boolean withMutations = req.includeMutations() == null || req.includeMutations();
            List<ControlVariableLab.Outcome> outcomes = withMutations
                    ? lab.run(req.transcript(), resolved.bundle()) : List.of();
            probe.applyMutations(report, outcomes);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("schemaVersion", VerificationReport.SCHEMA_VERSION);
            body.put("usage", "核实报告不产出质检 verdict；判定被门禁拒绝时仍产出核实报告。"
                    + "本接口未经治理管线（无 HITL/审计），不得作为正式合规结论。");
            body.put("boundCase", boundCase(resolved));
            body.put("report", report.snapshot());
            body.put("mutations", outcomes.stream().map(VerificationController::mutationMap).toList());
            body.put("defectGate", PipelineEvalGate.snapshot(gate.evaluateDefects(report)));
            body.put("regressionPreview", regression.fromFindings(report, req.transcript()).stream()
                    .map(c -> Map.<String, Object>of(
                            "id", c.id(), "name", c.name(),
                            "expectedVerdict", String.valueOf(c.expectedVerdict()),
                            "metadata", c.metadata())).toList());
            body.put("evidenceLines", evidenceLines(req.transcript(), report));
            body.put("ruleCatalog", ruleCatalogMap());
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    /** 缺陷分类、严重度口径与控制变量算子清单。 */
    @GetMapping("/classes")
    public Map<String, Object> classes() {
        Map<String, Object> out = new LinkedHashMap<>(probe.classes());
        out.put("mutations", lab.catalog());
        return out;
    }

    /** 规则目录：Rxx → 扣分项原文、判定依据、命中锚点等，供页面账本中规则ID悬停/点击释义。 */
    @GetMapping("/rules")
    public Map<String, Object> rules() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("title", ruleCatalogTitle());
        out.put("rules", ruleCatalogMap());
        return out;
    }

    private String ruleCatalogTitle() {
        return "真实质检规则目录（ID / 扣分项 / 判定依据）";
    }

    /** 把规则目录转成 Rxx -> 释义 Map，供页面按规则ID查询。 */
    private Map<String, Object> ruleCatalogMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (QcRuleCatalog.DeductionRule r : ruleCatalog.rules()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id());
            m.put("directory", nullToEmpty(r.directory()));
            m.put("rawNo", nullToEmpty(r.rawNo()));
            m.put("item", nullToEmpty(r.item()));
            m.put("deduction", nullToEmpty(r.deduction()));
            m.put("note", nullToEmpty(r.note()));
            m.put("question", nullToEmpty(r.question()));
            m.put("answer", nullToEmpty(r.answer()));
            m.put("anchors", r.anchors());
            m.put("responseRule", nullToEmpty(r.responseRule()));
            out.put(r.id(), m);
        }
        return out;
    }

    private static String nullToEmpty(String s) { return s == null ? "" : s; }

    public record RegressionRequest(String transcript, AdHocCaseInput caseData, String caseId,
                                    String version) {}

    /** 把本次核实的缺陷固化为回归评测集并落库（标签来自权威基准，非引擎输出）。 */
    @PostMapping("/regression")
    public ResponseEntity<Map<String, Object>> regression(@RequestBody RegressionRequest req) {
        if (req == null || req.transcript() == null || req.transcript().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "transcript 不能为空"));
        }
        try {
            Resolved resolved = resolve(req.caseData(), req.caseId(), req.transcript());
            VerificationReport report = probe.verify(req.transcript(), resolved.bundle());
            probe.applyMutations(report, lab.run(req.transcript(), resolved.bundle()));
            String version = req.version() == null || req.version().isBlank() ? "v1" : req.version();
            EvalSet set = regression.generateFromVerification(version, report, req.transcript());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", set.getName());
            out.put("version", set.getVersion());
            out.put("fingerprint", set.getFingerprint());
            out.put("caseCount", set.getCases().size());
            out.put("status", set.getStatus());
            out.put("defectGate", PipelineEvalGate.snapshot(gate.evaluateDefects(report)));
            return ResponseEntity.ok(out);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    // ---------- 权威基准解析 ----------

    private record Resolved(CaseBundle bundle, List<String> warnings, String source) {}

    private Resolved resolve(AdHocCaseInput caseData, String caseId, String transcript) {
        if (caseData != null) {
            AdHocCaseBundleFactory.AdHocBundle adhoc = factory.build(caseData);
            return new Resolved(adhoc.bundle(), adhoc.warnings(), "ADHOC_INPUT");
        }
        if (caseId != null && !caseId.isBlank()) {
            CaseBundle b = registry.get(caseId);
            if (b == null) throw new IllegalArgumentException("未注册的案例包 caseId=" + caseId);
            return new Resolved(b, List.of(), "REGISTRY");
        }
        CaseBundle matched = registry.bestMatch(normalizer.normalize(transcript), bindingGate);
        return new Resolved(matched == null ? loader.get() : matched, List.of(),
                matched == null ? "FALLBACK_BUILTIN" : "REGISTRY_BEST_MATCH");
    }

    private static Map<String, Object> boundCase(Resolved r) {
        CaseBundle b = r.bundle();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("caseId", b.caseId);
        m.put("version", String.valueOf(b.version));
        m.put("fingerprint", b.fingerprint());
        m.put("source", r.source());
        m.put("policyFields", b.policyData.size());
        m.put("questions", b.standardQuestions.size());
        m.put("bindingKeys", b.bindingKeys);
        m.put("dataGaps", b.dataGaps);
        m.put("warnings", r.warnings());
        return m;
    }

    private static Map<String, Object> mutationMap(ControlVariableLab.Outcome o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", o.id());
        m.put("name", o.name());
        m.put("hypothesis", o.hypothesis());
        m.put("expectation", o.expectation());
        m.put("changed", o.changed());
        m.put("asExpected", o.asExpected());
        m.put("defectCode", o.defectCode());
        m.put("defectClass", o.defectClass());
        m.put("severity", o.severity());
        m.put("attribution", o.attribution());
        m.put("note", o.note());
        m.put("baseline", ControlVariableLab.formatMetrics(o.baseline()));
        m.put("mutated", ControlVariableLab.formatMetrics(o.mutated()));
        return m;
    }

    /** 把 finding 引用的行号映射回原始文本，供页面回指原文。 */
    private static Map<String, String> evidenceLines(String transcript, VerificationReport report) {
        String[] lines = transcript.split("\\R", -1);
        Map<String, String> out = new TreeMap<>();
        List<Integer> wanted = new ArrayList<>();
        for (VerificationReport.Finding f : report.findings()) {
            for (int ln : f.lineNos()) if (!wanted.contains(ln)) wanted.add(ln);
        }
        wanted.sort(Integer::compareTo);
        for (int ln : wanted) {
            out.put(String.valueOf(ln), ln >= 1 && ln <= lines.length ? lines[ln - 1] : "");
        }
        return out;
    }
}
