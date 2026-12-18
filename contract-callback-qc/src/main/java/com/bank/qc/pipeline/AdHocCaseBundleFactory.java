package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自建案例包工厂：把「保单/客户信息 + 标准话术」的表格化输入转换为 CaseBundle。
 *
 * <p>只做格式转换与显式派生，不做语义猜测：
 * 绑定键/模板值按字段名候选表派生，缺失即留空（对应绑定字段记为不可观测）；
 * 脱敏值自动进白名单；L4b 所需但未提供的字段登记为数据缺口。</p>
 */
@Component
public class AdHocCaseBundleFactory {

    /** 绑定键 → 候选系统字段名（按优先级）。 */
    private static final Map<String, List<String>> BINDING_CANDIDATES = new LinkedHashMap<>();
    static {
        BINDING_CANDIDATES.put("customerMarker", List.of("客户标识", "客户称呼", "投保人姓名", "客户姓名"));
        BINDING_CANDIDATES.put("applicationDate", List.of("投保日期", "投保时间", "出单日期"));
        BINDING_CANDIDATES.put("productName", List.of("险种名称", "产品名称", "保险名称"));
        BINDING_CANDIDATES.put("agentNo", List.of("回访工号", "坐席工号", "工号"));
        BINDING_CANDIDATES.put("salesChannel", List.of("销售渠道", "出单渠道", "渠道"));
        BINDING_CANDIDATES.put("serviceHotline", List.of("客服热线", "服务热线", "公司电话"));
        BINDING_CANDIDATES.put("insuredName", List.of("被保险人姓名", "被保险人"));
        BINDING_CANDIDATES.put("agentName", List.of("销售人员姓名", "代理人姓名", "销售人员"));
        BINDING_CANDIDATES.put("idTail", List.of("投保人证件号码", "证件号码", "身份证后四", "证件尾号"));
        BINDING_CANDIDATES.put("receiptDate", List.of("回执签收日", "回执签收日期"));
    }

    /** 模板占位键 → 候选系统字段名。 */
    private static final Map<String, List<String>> TEMPLATE_CANDIDATES = new LinkedHashMap<>();
    static {
        TEMPLATE_CANDIDATES.put("customerMarker", BINDING_CANDIDATES.get("customerMarker"));
        TEMPLATE_CANDIDATES.put("applicationDate", BINDING_CANDIDATES.get("applicationDate"));
        TEMPLATE_CANDIDATES.put("productName", BINDING_CANDIDATES.get("productName"));
        TEMPLATE_CANDIDATES.put("salesChannel", BINDING_CANDIDATES.get("salesChannel"));
        TEMPLATE_CANDIDATES.put("agentNo", BINDING_CANDIDATES.get("agentNo"));
        TEMPLATE_CANDIDATES.put("serviceHotline", BINDING_CANDIDATES.get("serviceHotline"));
        TEMPLATE_CANDIDATES.put("coveragePeriod", List.of("保障期间（主险）", "保障期间", "保险期间"));
        TEMPLATE_CANDIDATES.put("paymentMethod", List.of("缴费方式", "缴费频率", "缴费年期类型"));
        TEMPLATE_CANDIDATES.put("premium", List.of("首期总保费", "险种保费", "保费"));
    }

    private static final List<String> BASE_MASK = List.of("***", "（空）", "…（截断", "（脱敏");
    private static final Pattern MASKED = Pattern.compile(".*[\\u4e00-\\u9fa5A-Za-z][*X]{2,}.*");
    private static final Pattern SCRIPT_NUMBERED =
            Pattern.compile("^\\s*(?:题\\s*)?(\\d{1,2})\\s*[.、:：)）]\\s*(.+)$");
    private static final Set<String> POLICY_HEADER_KEYS = Set.of("字段", "字段名", "项目", "key", "名称");
    private static final Set<String> POLICY_HEADER_VALUES = Set.of("值", "value", "内容");

    private final RuleJudgeMetadata metadata;

    public AdHocCaseBundleFactory(RuleJudgeMetadata metadata) {
        this.metadata = metadata;
    }

    public record AdHocBundle(CaseBundle bundle, List<String> warnings) {}

    public AdHocBundle build(AdHocCaseInput in) {
        if (in == null) throw new IllegalArgumentException("caseData 不能为空");
        List<String> warnings = new ArrayList<>();

        Map<String, String> policy = new LinkedHashMap<>();
        parsePolicyText(in.policyText(), policy, warnings);
        if (in.policyData() != null) {
            in.policyData().forEach((k, v) -> {
                if (k == null || k.isBlank()) return;
                if (policy.containsKey(k.trim())) {
                    warnings.add("保单字段重复，结构化参数覆盖文本值：" + k.trim());
                }
                policy.put(k.trim(), v == null ? "" : v.trim());
            });
        }

        List<CaseBundle.StandardQuestion> questions = new ArrayList<>();
        parseScriptText(in.scriptText(), questions, warnings);
        if (in.standardQuestions() != null) {
            for (AdHocCaseInput.QuestionInput q : in.standardQuestions()) {
                if (q == null || q.no() == null) {
                    warnings.add("结构化话术缺少题号，已跳过");
                    continue;
                }
                String script = firstNonBlank(q.script(), q.verbatim());
                if (script == null) {
                    warnings.add("题" + q.no() + " 缺少标准话术，已跳过");
                    continue;
                }
                questions.removeIf(existing -> existing.no == q.no());
                questions.add(toQuestion(q.no(), firstNonBlank(q.name(), "题" + q.no()), script,
                        q.checked(), Boolean.TRUE.equals(q.abnormal()), q.options()));
            }
        }
        if (in.checkedResults() != null) {
            in.checkedResults().forEach((key, value) -> {
                Integer no = parseNo(key == null ? "" : key);
                if (no == null) {
                    warnings.add("勾选结果题号无法解析：" + key);
                    return;
                }
                boolean hit = false;
                for (CaseBundle.StandardQuestion q : questions) {
                    if (q.no == no) {
                        q.checked = value == null || value.isBlank()
                                ? "未知（调用方未提供问卷勾选）" : value.trim();
                        hit = true;
                    }
                }
                if (!hit) warnings.add("勾选结果指向不存在的题号：" + key);
            });
        }
        questions.sort(java.util.Comparator.comparingInt(q -> q.no));

        if (policy.isEmpty()) {
            throw new IllegalArgumentException("保单/客户信息为空：需提供 policyText 或 policyData");
        }
        if (questions.isEmpty()) {
            throw new IllegalArgumentException("标准话术为空：需提供 scriptText 或 standardQuestions");
        }

        CaseBundle b = new CaseBundle();
        b.version = firstNonBlank(in.version(), "adhoc-1");
        b.sources = List.of("ADHOC_INPUT");
        b.policyData = policy;
        b.standardQuestions = questions;

        Map<String, String> binding = new LinkedHashMap<>();
        if (in.bindingKeys() != null) {
            in.bindingKeys().forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null && !v.isBlank()) binding.put(k.trim(), v.trim());
            });
        }
        derive(binding, policy, BINDING_CANDIDATES);
        b.bindingKeys = binding;

        Map<String, String> template = new LinkedHashMap<>();
        if (in.templateValues() != null) {
            in.templateValues().forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null && !v.isBlank()) template.put(k.trim(), v.trim());
            });
        }
        derive(template, policy, TEMPLATE_CANDIDATES);
        b.templateValues = template;

        Set<String> masks = new LinkedHashSet<>(BASE_MASK);
        if (in.maskWhitelist() != null) masks.addAll(in.maskWhitelist());
        for (String v : policy.values()) {
            if (v == null || v.isBlank()) continue;
            if (v.contains("*") || v.contains("（空）") || v.contains("（脱敏")
                    || v.contains("…（截断") || MASKED.matcher(v).matches()) {
                masks.add(v);
            }
        }
        b.maskWhitelist = new ArrayList<>(masks);

        List<String> gaps = new ArrayList<>();
        if (in.dataGaps() != null) gaps.addAll(in.dataGaps());
        for (RuleJudgeMetadata.Entry e : metadata.all()) {
            for (String required : e.requiredData) {
                if (required == null || required.isBlank()) continue;
                if (isScriptBased(required)) continue;
                if (policy.containsKey(required)) continue;
                String gap = e.id + " 需要：" + required;
                if (!gaps.contains(gap)) gaps.add(gap);
            }
        }
        b.dataGaps = gaps;

        List<CaseBundle.QualityConflict> conflicts = new ArrayList<>();
        if (in.conflictNotes() != null) {
            int i = 1;
            for (String note : in.conflictNotes()) {
                if (note == null || note.isBlank()) continue;
                CaseBundle.QualityConflict c = new CaseBundle.QualityConflict();
                c.id = "ADHOC-QC-" + String.format("%02d", i++);
                c.field = "调用方登记";
                c.resolution = "MANUAL_CONFIRM";
                c.note = note.trim();
                conflicts.add(c);
            }
        }
        b.qualityConflicts = conflicts;

        b.crossHints = List.of("自建案例：数据由调用方提供，绑定校验结果见 binding；未通过机器校验时不得作为合规结论");
        b.caseId = firstNonBlank(in.caseId(), "ADHOC-" + shortHash(policy, questions));
        return new AdHocBundle(b, warnings);
    }

    private static void derive(Map<String, String> target, Map<String, String> policy,
                               Map<String, List<String>> candidates) {
        for (Map.Entry<String, List<String>> e : candidates.entrySet()) {
            if (target.containsKey(e.getKey())) continue;
            for (String field : e.getValue()) {
                String v = policy.get(field);
                if (v != null && !v.isBlank()) {
                    target.put(e.getKey(), v);
                    break;
                }
            }
        }
    }

    private static void parsePolicyText(String text, Map<String, String> out, List<String> warnings) {
        if (text == null || text.isBlank()) return;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue;
            int idx = firstSeparator(line);
            if (idx < 0) {
                warnings.add("保单信息行无法解析（缺少分隔符）：" + clip(line, 40));
                continue;
            }
            String key = line.substring(0, idx).trim();
            String value = line.substring(idx + 1).trim();
            if (key.isEmpty()) {
                warnings.add("保单信息行缺少字段名：" + clip(line, 40));
                continue;
            }
            if (POLICY_HEADER_KEYS.contains(key.toLowerCase(java.util.Locale.ROOT))
                    && POLICY_HEADER_VALUES.contains(value.toLowerCase(java.util.Locale.ROOT))) {
                continue; // 表头行
            }
            if (out.containsKey(key)) warnings.add("保单字段重复，后者覆盖前者：" + key);
            if (value.isEmpty()) warnings.add("保单字段值为空：" + key);
            out.put(key, value);
        }
    }

    private static int firstSeparator(String line) {
        int best = -1;
        for (String sep : List.of("：", ":", "=", "\t", "|", "｜")) {
            int i = line.indexOf(sep);
            if (i > 0 && (best < 0 || i < best)) best = i;
        }
        return best;
    }

    private static void parseScriptText(String text, List<CaseBundle.StandardQuestion> out,
                                        List<String> warnings) {
        if (text == null || text.isBlank()) return;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue;
            if (line.contains("|") || line.contains("｜") || line.contains("\t")) {
                String[] cols = line.split("[|｜\\t]", -1);
                List<String> cells = new ArrayList<>();
                for (String c : cols) {
                    String t = c.trim();
                    if (!t.isEmpty()) cells.add(t);
                }
                if (cells.isEmpty()) continue;
                if (cells.get(0).contains("题号") || cells.get(0).contains("序号")) continue; // 表头
                Integer no = parseNo(cells.get(0));
                if (no == null) {
                    warnings.add("话术行题号无法解析：" + clip(line, 40));
                    continue;
                }
                String name;
                String script;
                String checked = null;
                if (cells.size() >= 3) {
                    name = cells.get(1);
                    script = cells.get(2);
                    if (cells.size() >= 4) checked = cells.get(3);
                } else {
                    name = "题" + no;
                    script = cells.get(1);
                }
                out.removeIf(q -> q.no == no);
                out.add(toQuestion(no, name, script, checked, false, null));
                continue;
            }
            Matcher m = SCRIPT_NUMBERED.matcher(line);
            if (m.matches()) {
                int no = Integer.parseInt(m.group(1));
                out.removeIf(q -> q.no == no);
                out.add(toQuestion(no, "题" + no, m.group(2).trim(), null, false, null));
                continue;
            }
            warnings.add("话术行无法解析（需「题号｜题目｜话术」或「题号：话术」）：" + clip(line, 40));
        }
    }

    private static Integer parseNo(String cell) {
        Matcher m = Pattern.compile("(\\d{1,2})").matcher(cell);
        return m.find() ? Integer.parseInt(m.group(1)) : null;
    }

    private static CaseBundle.StandardQuestion toQuestion(int no, String name, String script,
                                                          String checked, boolean abnormal,
                                                          List<String> options) {
        CaseBundle.StandardQuestion q = new CaseBundle.StandardQuestion();
        q.no = no;
        q.name = name;
        q.verbatim = script;
        // 自建案例不做占位符抽取：模板即逐字话术，渲染结果必然与 verbatim 一致。
        q.template = script;
        q.placeholderKeys = new ArrayList<>();
        q.abnormal = abnormal;
        q.checked = checked == null || checked.isBlank() ? "未知（调用方未提供问卷勾选）" : checked;
        q.options = options == null ? new ArrayList<>() : new ArrayList<>(options);
        return q;
    }

    /** 话术类权威数据由题目单元提供，不算保单字段缺口。 */
    private static boolean isScriptBased(String required) {
        return required.contains("话术") || required.contains("题") || required.contains("单元")
                || required.contains("词表") || required.contains("覆盖") || required.contains("序列");
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return null;
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }

    private static String shortHash(Map<String, String> policy, List<CaseBundle.StandardQuestion> qs) {
        StringBuilder sb = new StringBuilder(policy.toString());
        for (CaseBundle.StandardQuestion q : qs) sb.append('|').append(q.no).append(':').append(q.verbatim);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        } catch (Exception e) {
            return "UNKNOWN";
        }
    }
}
