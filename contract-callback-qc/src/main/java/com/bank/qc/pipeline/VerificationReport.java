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
    /** 识别过程 6 步的固化轨迹：每步的检查对象、产物、结论。 */
    private final List<Map<String, Object>> trace = new ArrayList<>();
    private final Map<String, Object> benchmark = new LinkedHashMap<>();

    public void add(Finding f) { findings.add(f); }
    public void addAll(List<Finding> fs) { findings.addAll(fs); }

    public void addTrace(String step, String name, String artifact, String result) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("step", step);
        row.put("name", name);
        row.put("artifact", artifact == null ? "" : artifact);
        row.put("result", result == null ? "" : result);
        trace.add(row);
    }

    public Map<String, Object> benchmark() { return benchmark; }
    public List<Finding> findings() { return findings; }
    public List<Map<String, Object>> trace() { return trace; }

    public List<Finding> blockingFindings() {
        return findings.stream().filter(Finding::blocking).toList();
    }

    /** 识别过程是否完整走完 6 步。 */
    public boolean identificationComplete() { return trace.size() >= REQUIRED_TRACE_STEPS; }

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
        out.put("defectDetected", !findings.isEmpty());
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
