package com.bank.qc.pipeline;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 核实诊断报告：把「识别工程缺陷的过程」变成一等产物。
 *
 * <p>不是判定结论，而是「机器看到的是否正确」的对照检查结果。
 * 每条 finding 必须给出证据行号、权威期望值、引擎观测值、差异归属与回归用例建议，
 * 以便像当初人工核实一样可回放、可回归、可证伪。</p>
 *
 * <p>两层轨迹：trace 是兼容视图（步/检查对象/how/产物/结论/guarantee）；
 * recognitionSteps 是逐步自证账本（权威输入/判定准则/证据检查点/正确性保证/可证伪条件）。
 * 后者才能真正回答「每一步怎么识别、凭什么认为对、什么情况下算错」。</p>
 *
 * <p>纪律：本报告永不包含 verdict。核实与判定分离——
 * 判定被门禁拒绝时，核实报告照常产出，且这本身就是最有价值的产物。</p>
 */
public class VerificationReport {

    public static final String SCHEMA_VERSION = "verification-report/1.0";

    public static final String SEV_BLOCKER = "BLOCKER";
    public static final String SEV_ERROR = "ERROR";
    public static final String SEV_WARN = "WARN";
    public static final String SEV_INFO = "INFO";

    /** 严重度优先级：越靠前越严重。 */
    private static final List<String> SEVERITY_ORDER = List.of(SEV_BLOCKER, SEV_ERROR, SEV_WARN, SEV_INFO);

    /** 识别过程 6 步；缺任何一步都视为「识别过程未工程化」。 */
    public static final int REQUIRED_TRACE_STEPS = 6;

    /** 缺陷识别结果。 */
    public record Finding(String code, String defectClass, String severity,
                          List<Integer> lineNos, String expected, String observed,
                          String detail, String attribution, String regressionCase) {

        public Finding {
            lineNos = lineNos == null ? List.of() : List.copyOf(lineNos);
            expected = expected == null ? "" : expected;
            observed = observed == null ? "" : observed;
            detail = detail == null ? "" : detail;
            attribution = attribution == null ? "" : attribution;
            regressionCase = regressionCase == null ? "" : regressionCase;
        }

        /** 是否属于会阻断发布的未修复缺陷。 */
        public boolean blocking() {
            return SEV_BLOCKER.equals(severity) || SEV_ERROR.equals(severity);
        }
    }

    private final List<Finding> findings = new ArrayList<>();
    /** 识别过程轨迹：每步如何识别、产物、结论与正确性保证（兼容视图）。 */
    private final List<Map<String, Object>> trace = new ArrayList<>();
    /** 逐步自证账本：每步显式给出权威输入、判定准则、证据、结论、保证与可证伪条件。 */
    private final List<RecognitionStep> recognitionSteps = new ArrayList<>();
    private final Map<String, Object> benchmark = new LinkedHashMap<>();

    public void add(Finding f) { findings.add(f); }
    public void addAll(List<Finding> fs) { findings.addAll(fs); }

    public void addTrace(String step, String name, String how, String artifact,
                         String result, String guarantee) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("step", step);
        row.put("name", name);
        row.put("how", how == null ? "" : how);
        row.put("artifact", artifact == null ? "" : artifact);
        row.put("result", result == null ? "" : result);
        row.put("guarantee", guarantee == null ? "" : guarantee);
        trace.add(row);
    }

    public void addStep(RecognitionStep s) { if (s != null) recognitionSteps.add(s); }

    public Map<String, Object> benchmark() { return benchmark; }
    public List<Finding> findings() { return findings; }
    public List<Map<String, Object>> trace() { return trace; }
    public List<RecognitionStep> recognitionSteps() { return recognitionSteps; }

    public List<Finding> blockingFindings() {
        return findings.stream().filter(Finding::blocking).toList();
    }

    /** 识别过程是否完整走完 6 步。 */
    public boolean identificationComplete() { return trace.size() >= REQUIRED_TRACE_STEPS; }

    /** 逐步账本是否每一步都自证（权威输入/准则/证据/结论/保证/可证伪齐全）。 */
    public boolean recognitionExplicit() {
        return recognitionSteps().size() >= REQUIRED_TRACE_STEPS
                && recognitionSteps().stream().allMatch(RecognitionStep::selfContained);
    }

    /** 正确性保证摘要：让用户看到「凭什么认为每一步都对、如何证伪」。 */
    public Map<String, Object> recognitionGuarantee() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaVersion", RecognitionStep.SCHEMA_VERSION);
        m.put("steps", recognitionSteps().size());
        m.put("selfContainedSteps", recognitionSteps().stream()
                .filter(RecognitionStep::selfContained).count());
        m.put("allSelfContained", recognitionExplicit());
        Map<String, Integer> byGuarantee = new TreeMap<>();
        Map<String, Integer> byPhase = new TreeMap<>();
        for (RecognitionStep s : recognitionSteps()) {
            byPhase.merge(s.phase(), 1, Integer::sum);
            for (RecognitionStep.Guarantee g : s.guarantees()) {
                byGuarantee.merge(g.name(), 1, Integer::sum);
            }
        }
        m.put("byGuarantee", byGuarantee);
        m.put("byPhase", byPhase);
        m.put("authorityInferenceByLlm", "NONE");
        m.put("note", "每步给出权威输入、判定准则、证据检查点、结论、正确性保证与可证伪条件；"
                + "期望值不得来自 LLM 推断。任一步 selfContained=false 即识别过程未显式化。");
        return m;
    }

    public String maxSeverity() {
        for (String s : SEVERITY_ORDER) {
            for (Finding f : findings) if (s.equals(f.severity())) return s;
        }
        return "NONE";
    }

    public Map<String, Integer> countByClass() {
        Map<String, Integer> m = new TreeMap<>();
        for (Finding f : findings) m.merge(f.defectClass(), 1, Integer::sum);
        return m;
    }

    public Map<String, Integer> countBySeverity() {
        Map<String, Integer> m = new TreeMap<>();
        for (Finding f : findings) m.merge(f.severity(), 1, Integer::sum);
        return m;
    }

    public List<String> regressionCases() {
        List<String> out = new ArrayList<>();
        for (Finding f : findings) {
            if (!f.regressionCase().isBlank() && !out.contains(f.regressionCase())) out.add(f.regressionCase());
        }
        return out;
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemaVersion", SCHEMA_VERSION);
        out.put("caseId", benchmark.getOrDefault("caseId", ""));
        out.put("identificationComplete", identificationComplete());
        out.put("recognitionExplicit", recognitionExplicit());
        out.put("maxSeverity", maxSeverity());
        out.put("blockingCount", blockingFindings().size());
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", findings.size());
        summary.put("byClass", countByClass());
        summary.put("bySeverity", countBySeverity());
        summary.put("regressionCases", regressionCases());
        out.put("summary", summary);
        out.put("benchmark", benchmark);
        out.put("trace", trace);
        out.put("recognitionSteps", recognitionSteps().stream().map(RecognitionStep::snapshot).toList());
        out.put("recognitionGuarantee", recognitionGuarantee());
        out.put("findings", findings.stream().map(VerificationReport::findingMap).toList());
        return out;
    }

    private static Map<String, Object> findingMap(Finding f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", f.code());
        m.put("defectClass", f.defectClass());
        m.put("severity", f.severity());
        m.put("blocking", f.blocking());
        m.put("lineNos", f.lineNos());
        m.put("expected", f.expected());
        m.put("observed", f.observed());
        m.put("detail", f.detail());
        m.put("attribution", f.attribution());
        m.put("regressionCase", f.regressionCase());
        return m;
    }
}
