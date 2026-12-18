package com.bank.qc.pipeline;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    private static final Set<String> MANUAL_NOTE_CODES =
            Set.of("QUALITY_CONFLICT_MANUAL", "BINDING_MANUAL_CONFLICT");

    private static final Map<String, String> FIELD_LABELS = Map.ofEntries(
            Map.entry("customerMarker", "客户标识"),
            Map.entry("applicationDate", "投保日期"),
            Map.entry("productName", "险种名称"),
            Map.entry("agentNo", "回访工号"),
            Map.entry("salesChannel", "销售渠道"),
            Map.entry("serviceHotline", "客服热线"),
            Map.entry("insuredName", "被保险人姓名"),
            Map.entry("agentName", "销售人员姓名"),
            Map.entry("idTail", "证件号后四位"),
            Map.entry("receiptDate", "回执签收日"));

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

    /**
     * 人话版摘要：结论先行 + 需人工留意/已人工确认清单。
     * 只做「机器有没有看对」的汇总，不产出合规/违规结论。
     */
    public Map<String, Object> humanSummary() {
        int blocking = blockingFindings().size();
        boolean complete = identificationComplete() && recognitionExplicit();
        Map<String, List<Finding>> groups = new LinkedHashMap<>();
        List<Finding> manualNotes = new ArrayList<>();
        for (Finding f : findings) {
            if (MANUAL_NOTE_CODES.contains(f.code())) {
                manualNotes.add(f);
                continue;
            }
            if (SEV_BLOCKER.equals(f.severity()) || SEV_ERROR.equals(f.severity()) || SEV_WARN.equals(f.severity())) {
                groups.computeIfAbsent(f.code(), k -> new ArrayList<>()).add(f);
            }
        }
        List<Map<String, Object>> attention = new ArrayList<>();
        for (Map.Entry<String, List<Finding>> e : groups.entrySet()) {
            List<Finding> list = e.getValue();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("severity", worstSeverity(list));
            item.put("code", e.getKey());
            item.put("title", titleFor(e.getKey()));
            item.put("detail", detailFor(e.getKey(), list));
            item.put("lineNos", linesOf(list));
            attention.add(item);
        }
        attention.sort((a, b) -> Integer.compare(
                severityRank(String.valueOf(a.get("severity"))),
                severityRank(String.valueOf(b.get("severity")))));

        List<Map<String, Object>> confirmed = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Finding f : manualNotes) {
            if (!seen.add(f.observed())) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("title", titleFor(f.code()));
            item.put("detail", f.observed());
            confirmed.add(item);
        }

        boolean trustworthy = complete && blocking == 0;
        String tone = !trustworthy ? "no" : (attention.isEmpty() ? "ok" : "warn");
        String headline;
        if (!complete) {
            headline = "识别过程未完整走完 6 步或要素不全，机器识别暂不可复核；\n"
                    + "（仅评识别过程，不代表这单合规或违规）";
        } else if (blocking > 0) {
            headline = "发现 " + blocking + " 项阻断级识别缺陷，机器识别暂不可采信，需先修复；\n"
                    + "（仅评识别过程，不代表这单合规或违规）";
        } else if (!attention.isEmpty()) {
            headline = "6 步识别过程全部走通，机器识别过程可复核；0 项阻断，"
                    + attention.size() + " 类事项请人工留意。\n"
                    + "（仅评机器有没有看对，不代表这单合规或违规）";
        } else {
            headline = "6 步识别过程全部走通，机器识别过程可复核；未发现需要人工处理的问题。\n"
                    + "（仅评机器有没有看对，不代表这单合规或违规）";
        }

        // 阻断原因置顶：不可采信时第一条就说清楚为什么，不再让人从「已确认口径」里翻
        List<Map<String, Object>> blockingReasons = new ArrayList<>();
        for (Finding f : blockingFindings()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("title", titleFor(f.code()));
            item.put("detail", detailFor(f.code(), List.of(f)));
            item.put("severity", f.severity());
            item.put("lineNos", f.lineNos());
            blockingReasons.add(item);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("headline", headline);
        out.put("trust", trustworthy ? "可采信" : "暂不可采信");
        out.put("trustScope", "仅指机器对识别材料的判读过程，不含合规/违规结论");
        out.put("tone", tone);
        out.put("explain", "这份核实只说明机器有没有看对识别材料，不给出合规或违规结论；"
                + "合规结论请走质检主接口。");
        out.put("blockingReasons", blockingReasons);
        out.put("attention", attention);
        out.put("confirmed", confirmed);
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", findings.size());
        stats.put("blocking", blocking);
        stats.put("warn", countBySeverity().getOrDefault(SEV_WARN, 0));
        stats.put("info", countBySeverity().getOrDefault(SEV_INFO, 0));
        out.put("stats", stats);
        return out;
    }

    private static String titleFor(String code) {
        switch (code) {
            case "ROLE_MARKER_MISSING": return "存在没有角色标记的对话行";
            case "TIMESTAMP_IN_BODY": return "正文里残留时间戳";
            case "EVIDENCE_LINE_BROKEN": return "证据行号对不上原文";
            case "FACT_NOT_AUTHORITATIVE": return "识别出保单/客户信息里没有的事实";
            case "CLASSIFICATION_NOT_REPRODUCIBLE": return "应答分类无法独立复算";
            case "CLEANING_SENSITIVE_CLASSIFICATION": return "旧引擎清洗差异（仅对照）";
            case "ALIGNMENT_LOW_COVERAGE": return "坐席话对标准题的对齐率偏低";
            case "TEMPLATE_VERBATIM_MISMATCH": return "话术渲染与材料不逐字一致";
            case "REMEDIATION_CHAIN_TRUNCATED": return "解释/再确认链被截断";
            case "DUPLICATE_QUESTION_ALIGNMENT": return "同一题出现多次坐席发问";
            case "UNALIGNED_AGENT_TURN": return "有坐席话没对上标准题";
            case "CHECKED_RESULT_MISSING": return "问卷勾选结果缺失";
            case "AUTHORITATIVE_DATA_GAP": return "系统数据有缺口";
            case "QUALITY_CONFLICT_MANUAL":
            case "BINDING_MANUAL_CONFLICT": return "口径已人工确认";
            case "BINDING_REJECTED": return "案例绑定被拒绝（跨单或证据不足）";
            case "BINDING_FIELD_MISMATCH": return "关键字段与保单/客户信息不一致";
            case "BINDING_UNOBSERVABLE": return "有保单字段录音里没提到";
            case "BINDING_KEY_EXPECTED_MISSING": return "部分绑定字段系统侧没有值";
            case "RESPONSE_UNCLASSIFIED": return "有客户应答未归入五类";
            default: return code;
        }
    }

    private static String detailFor(String code, List<Finding> list) {
        Finding first = list.get(0);
        switch (code) {
            case "CLEANING_SENSITIVE_CLASSIFICATION":
                return "旧引擎未清洗时的差异只作对照（" + first.observed()
                        + "）；原因是旧引擎没剥时间戳，不影响本次核实结论，也不是本轮识别缺陷";
            case "CHECKED_RESULT_MISSING":
                return headlineOf(first.observed()) + "，勾选类规则只能转人工（不用模型或话术去猜）";
            case "AUTHORITATIVE_DATA_GAP":
                return headlineOf(first.observed()).replace("缺口", "系统字段缺口")
                        + "（例如出生日期、证件号后四位），已登记转人工，没有用推断补全";
            case "BINDING_KEY_EXPECTED_MISSING": {
                String keys = first.observed().replace("缺少", "").trim();
                String[] parts = keys.isBlank() ? new String[0] : keys.split("、");
                return "系统侧缺少 " + parts.length + " 个绑定字段的期望值："
                        + labels(List.of(parts)) + "；录音即使提到也不参与比对";
            }
            case "BINDING_UNOBSERVABLE": {
                String[] parts = first.observed().split("、");
                return "录音中没有提到 " + parts.length + " 个保单字段：" + labels(List.of(parts))
                        + "（未参与比对，不等于一致）";
            }
            case "UNALIGNED_AGENT_TURN": {
                List<String> parts = new ArrayList<>();
                for (Finding f : list) {
                    String where = f.lineNos().isEmpty() ? "" : "第 " + f.lineNos().get(0) + " 行";
                    parts.add(where + "「" + shortText(f.detail(), 30) + "」");
                }
                return "共 " + list.size() + " 句：" + String.join("；", parts)
                        + "，请人工确认是否属于澄清或收尾语";
            }
            case "DUPLICATE_QUESTION_ALIGNMENT": {
                List<Integer> lines = linesOf(list);
                return (lines.isEmpty() ? "" : "第 " + joinInts(lines) + " 行：") + first.observed()
                        + "，请人工确认是否属于正常追问/再确认";
            }
            case "RESPONSE_UNCLASSIFIED": {
                List<String> parts = new ArrayList<>();
                for (Finding f : list) {
                    String quoted = quoted(f.detail());
                    String where = f.lineNos().isEmpty() ? "" : "第 " + f.lineNos().get(0) + " 行";
                    parts.add(where + (quoted.isBlank() ? "" : "「" + quoted + "」"));
                }
                return String.join("、", parts) + "未归入明确/含糊/否定/不配合/未回应五类应答，需人工确认";
            }
            case "BINDING_FIELD_MISMATCH": {
                List<String> parts = new ArrayList<>();
                for (Finding f : list) {
                    String d = f.detail().isBlank() ? f.observed() : f.detail();
                    int idx = d.indexOf(':');
                    String text = idx > 0
                            ? fieldLabel(d.substring(0, idx)) + "：" + d.substring(idx + 1).trim()
                            .replace("系统=", "保单/系统=").replace(" / ", "，")
                            : d;
                    if (!text.isBlank() && !parts.contains(text)) parts.add(text);
                }
                return String.join("；", parts);
            }
            default: {
                List<String> parts = new ArrayList<>();
                for (Finding f : list) {
                    String text = f.detail().isBlank() ? f.observed() : f.detail();
                    if (!text.isBlank() && !parts.contains(text)) parts.add(text);
                }
                return String.join("；", parts);
            }
        }
    }

    private static String headlineOf(String observed) {
        if (observed == null) return "";
        int idx = observed.indexOf('：');
        return idx > 0 ? observed.substring(0, idx) : observed;
    }

    private static String shortText(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static String quoted(String text) {
        if (text == null) return "";
        int start = text.indexOf('「');
        int end = start < 0 ? -1 : text.indexOf('」', start + 1);
        return end > start ? text.substring(start + 1, end) : "";
    }

    static String fieldLabel(String keyOrAssignment) {
        String key = keyOrAssignment == null ? "" : keyOrAssignment;
        int eq = key.indexOf('=');
        if (eq >= 0) key = key.substring(0, eq);
        key = key.trim();
        return FIELD_LABELS.getOrDefault(key, key);
    }

    static String labels(List<String> items) {
        List<String> out = new ArrayList<>();
        for (String s : items) {
            if (s != null && !s.isBlank()) out.add(fieldLabel(s));
        }
        return String.join("、", out);
    }

    private static List<Integer> linesOf(List<Finding> list) {
        List<Integer> out = new ArrayList<>();
        for (Finding f : list) {
            for (Integer n : f.lineNos()) {
                if (n != null && !out.contains(n)) out.add(n);
            }
        }
        out.sort(Integer::compareTo);
        return out;
    }

    private static String joinInts(List<Integer> values) {
        List<String> out = new ArrayList<>();
        for (Integer v : values) out.add(String.valueOf(v));
        return String.join("、", out);
    }

    private static String worstSeverity(List<Finding> list) {
        for (String s : SEVERITY_ORDER) {
            for (Finding f : list) {
                if (s.equals(f.severity())) return s;
            }
        }
        return SEV_INFO;
    }

    private static int severityRank(String severity) {
        int idx = SEVERITY_ORDER.indexOf(severity);
        return idx < 0 ? SEVERITY_ORDER.size() : idx;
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
        out.put("humanSummary", humanSummary());
        out.put("benchmark", benchmark);
        out.put("trace", trace);
        out.put("recognitionSteps", recognitionSteps().stream()
                .map(s -> {
                    Map<String, Object> m = s.snapshot();
                    m.put("displayConclusion", s.displayConclusion(blockerHintFor(s)));
                    return m;
                }).toList());
        out.put("recognitionGuarantee", recognitionGuarantee());
        out.put("findings", findings.stream().map(VerificationReport::findingMap).toList());
        return out;
    }

    /** 按本步关联的缺陷码，兑换首条阻断缺陷的人话标题，供未通过步骤直接显示原因。 */
    private String blockerHintFor(RecognitionStep s) {
        // 优先用阻断缺陷；没有阻断级时，未通过步骤也要给出本步最严重缺陷的人话标题
        List<Finding> candidates = new ArrayList<>(blockingFindings());
        if (candidates.isEmpty()) candidates.addAll(findings);
        for (String code : s.findingCodes()) {
            for (Finding f : candidates) {
                if (code.equals(f.code())) return titleFor(f.code()) + "：" + detailFor(f.code(), List.of(f));
            }
        }
        // 没有对应缺陷码时，直接引用未通过的核对点，保证「未通过」一定带原因
        for (RecognitionStep.Checkpoint c : s.checkpoints()) {
            String o = c.outcome();
            if (o.contains("不通过") || o.contains("不满足") || o.contains("不符合")) {
                return c.criterion() + "未满足：期望「" + c.expected() + "」，实测「" + c.observed() + "」";
            }
        }
        return "";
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
