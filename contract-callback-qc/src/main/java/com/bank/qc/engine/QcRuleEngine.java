package com.bank.qc.engine;

import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.qc.engine.QcRuleCatalog.DeductionRule;
import com.bank.qc.model.QcResult;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 新契约回访质检规则引擎（真实业务规则）。
 *
 * <p>规则数据来自 Excel 识别结果：25 条扣分规则 + 五类应答词库。判定分三层：</p>
 * <ol>
 *   <li>确定性违规：命中材料明文禁止的话术/程度词/错误告知，或应答与处理口径冲突；</li>
 *   <li>条件补救：客户触发特定情形（如报证件号、称未收保单）后坐席未做规定补救动作；</li>
 *   <li>语义比对：需与回访系统问卷话术/勾选答案/保单信息比对，引擎给出复核提示，不自动扣分。</li>
 * </ol>
 * 每条问题都带真实规则编号、原文摘要、证据行与命中词，可直接回放审计。
 */
@Component
public class QcRuleEngine {

    private final QcRuleCatalog catalog;
    private final ResponseClassifier classifier;

    public QcRuleEngine(QcRuleCatalog catalog, ResponseClassifier classifier) {
        this.catalog = catalog;
        this.classifier = classifier;
    }

    /** 供旧调用/单测使用：自建规则目录与分类器。 */
    public QcRuleEngine() {
        this(sharedCatalog(), sharedClassifier());
    }

    private static final class Shared {
        static final QcRuleCatalog CATALOG = new QcRuleCatalog(new com.fasterxml.jackson.databind.ObjectMapper());
        static final ResponseClassifier CLASSIFIER = new ResponseClassifier(new com.fasterxml.jackson.databind.ObjectMapper());
    }
    private static QcRuleCatalog sharedCatalog() { return Shared.CATALOG; }
    private static ResponseClassifier sharedClassifier() { return Shared.CLASSIFIER; }

    /** 静态兼容入口：返回真实规则的默认 SkillRuleSpec（25 条扣分规则）。 */
    public static SkillRuleSpec defaultSpec() { return sharedCatalog().defaultSpec(); }

    /** 每条规则出现即违规的精确话术（从规则原文提炼，避免用宽泛 anchors 误伤）。 */
    private static final Map<String, List<String>> PRESENCE = Map.ofEntries(
            Map.entry("R09", List.of("这点您都了解", "这点您都清楚", "您都明白了吗", "这点明白了吗", "都清楚了吧")),
            Map.entry("R10", List.of("基本", "大概", "相关", "一定")),
            Map.entry("R11", List.of("最长", "最高")),
            Map.entry("R23", List.of("现金价值大于", "大于您所交的保费", "退还给您的现金价值大于")),
            Map.entry("R24", List.of("不会有任何影响", "不会对保险有影响", "不会对保险有任何影响"))
    );

    /** 条件触发词 → 补救锚点：客户触发条件后，坐席必须出现补救动作，否则违规。 */
    private static final Map<String, ConditionRule> CONDITIONS = Map.ofEntries(
            Map.entry("R03", new ConditionRule(List.of("港澳通行证", "回乡证"), List.of("换证编码", "换证编号", "01", "02"), "换证编码提示与再次核对")),
            Map.entry("R08", new ConditionRule(List.of("没收到电子保单", "未收到电子保单", "没收到保险合同", "电子保单没收到", "纸质保单"), List.of("再次确认", "是否收到", "收到电子保单"), "再次确认系统显示的保单是否收到")),
            Map.entry("R19", new ConditionRule(List.of("我去存钱", "我去存款", "存钱的时候", "存款的时候"), List.of("是否理解购买的是保险", "理解购买的是保险"), "澄清后询问是否理解购买的是保险")),
            Map.entry("R21", new ConditionRule(List.of("他让我说", "她让我说", "我妈让我", "我爸让我", "旁边的人说"), List.of("重新确认", "请您自己", "本人回答"), "对他人引导的回答重新确认")),
            Map.entry("R25", new ConditionRule(List.of("电子保单发送日期", "电子保单下载日期", "什么时候能下载电子保单"), List.of("回执签收日期"), "按系统回执签收日期应答"))
    );

    /** 需与系统数据比对、引擎不自动扣分的规则（给出人工复核提示）。 */
    private static final List<String> SEMANTIC_REVIEW = List.of(
            "R01", "R02", "R04", "R05", "R06", "R07", "R15", "R16", "R22");

    private record ConditionRule(List<String> triggers, List<String> remedies, String remedyLabel) {}

    private static final Pattern AGENT_LINE = Pattern.compile("^\\s*(坐席|客服|agent|bank|销售)[:：]?\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CUSTOMER_LINE = Pattern.compile("^\\s*(客户|用户|customer|client)[:：]?\\s*(.*)$", Pattern.CASE_INSENSITIVE);

    public QcResult inspect(String transcript) { return inspect(transcript, defaultSpec()); }

    public QcResult inspect(String transcript, SkillRuleSpec spec) {
        long start = System.currentTimeMillis();
        QcResult result = new QcResult();
        result.setTranscriptHash(sha256(transcript == null ? "" : transcript));
        result.setModel("real-rules:v" + catalog.size() + ":" + (spec == null ? "default" : spec.fingerprint()));

        if (transcript == null || transcript.isBlank()) {
            result.setVerdict("MANUAL_REVIEW");
            result.setRiskLevel("HIGH");
            result.setSummary("转写文本为空，无法质检，转人工复核");
            result.setTotalLines(0);
            result.setElapsedMs(System.currentTimeMillis() - start);
            return result;
        }

        String[] lines = transcript.split("\\R");
        List<Utterance> turns = parse(lines);
        String agentAll = joinTexts(turns.stream().filter(u -> u.agent).map(u -> u.text).toList());
        result.setTotalLines(lines.length);
        result.setAgentName(extract(agentAll, "(?:我是|坐席|客服)[^，。]{0,10}([\\u4e00-\\u9fa5]{2,4})"));
        result.setCustomerName(extract(agentAll, "([\\u4e00-\\u9fa5]{2,4})(?:先生|女士)"));
        result.setContractNo(extract(agentAll, "(?:合同号|保单号)[^0-9A-Za-z]{0,4}([0-9A-Za-z]{6,20})"));
        result.setProductName(extract(agentAll, "([\\u4e00-\\u9fa5A-Za-z0-9]{2,20})(?:产品|保险|计划)"));

        List<DeductionRule> effective = catalog.effectiveRules(spec);

        List<QcResult.CheckItem> checks = new ArrayList<>();
        List<QcResult.Issue> issues = new ArrayList<>();
        int violations = 0;
        int reviewHints = 0;

        // ① SkillsHub 下发的禁用话术：命中即违规（版本/灰度新增话术会真实改变判定）
        if (spec != null) {
            for (Map.Entry<String, String> forbidden : spec.forbidden().entrySet()) {
                for (Utterance u : turns) {
                    if (!u.agent) continue;
                    if (u.textLower().contains(forbidden.getKey().toLowerCase(Locale.ROOT))) {
                        violations++;
                        QcResult.Issue issue = new QcResult.Issue();
                        issue.setCode("FORBIDDEN_PHRASE");
                        issue.setSeverity("HIGH");
                        issue.setLineNo(u.lineNo);
                        issue.setQuote(clip(u.text));
                        issue.setDetail("禁用话术「" + forbidden.getKey() + "」：" + forbidden.getValue());
                        issues.add(issue);
                        break;
                    }
                }
            }
        }

        for (DeductionRule rule : effective) {
            QcResult.CheckItem item = new QcResult.CheckItem();
            item.setCode(rule.id());
            item.setLabel(rule.label());
            Violation v = detect(rule, turns);
            item.setPassed(v == null);
            item.setEvidence(v == null ? "未命中" : evidenceText(v));
            checks.add(item);

            if (v != null) {
                violations++;
                QcResult.Issue issue = new QcResult.Issue();
                issue.setCode(rule.id());
                issue.setSeverity("HIGH");
                issue.setLineNo(v.lineNo);
                issue.setQuote(clip(v.quote));
                issue.setDetail(rule.id() + " 扣" + rule.deduction() + "：" + v.reason
                        + "｜规则：" + clip(rule.item(), 70));
                issues.add(issue);
            } else if (SEMANTIC_REVIEW.contains(rule.id()) && triggeredBySystemData(rule, turns)) {
                reviewHints++;
                QcResult.Issue issue = new QcResult.Issue();
                issue.setCode(rule.id() + "_REVIEW");
                issue.setSeverity("MEDIUM");
                issue.setLineNo(-1);
                issue.setQuote("需比对系统数据");
                issue.setDetail(rule.id() + "：" + clip(rule.item(), 60)
                        + (rule.note().isEmpty() ? "" : "｜" + rule.note()));
                issues.add(issue);
            }
        }

        // 客户应答分类证据（材料 Sheet2），写入 issues 便于页面/审计回放。
        List<String> responseEvidence = responseEvidence(turns);
        result.setResponseCategories(responseEvidence);

        result.setMandatoryItems(checks);
        result.setIssues(issues);
        result.setDeduction(violations * 30);

        if (violations > 0) {
            result.setVerdict("FAIL");
            result.setRiskLevel("HIGH");
            result.setSummary("命中 " + violations + " 条真实扣分规则，合计扣 " + (violations * 30)
                    + " 分；另有 " + reviewHints + " 项需比对系统数据，判定不通过");
        } else if (reviewHints > 0) {
            result.setVerdict("MANUAL_REVIEW");
            result.setRiskLevel("MEDIUM");
            result.setSummary("未命中确定性违规；有 " + reviewHints
                    + " 条规则需与回访系统问卷/保单信息比对，转人工复核");
        } else {
            result.setVerdict("PASS");
            result.setRiskLevel("LOW");
            result.setSummary("按 " + effective.size() + " 条真实扣分规则检查，未命中违规，判定通过");
        }
        result.setElapsedMs(System.currentTimeMillis() - start);
        return result;
    }

    /** 对单条规则做确定性判定；返回 null 表示未命中。 */
    private Violation detect(DeductionRule rule, List<Utterance> turns) {
        String id = rule.id();

        // ① 出现即违规的话术
        List<String> phrases = PRESENCE.get(id);
        if (phrases != null) {
            for (Utterance u : turns) {
                if (!u.agent) continue;
                for (String p : phrases) {
                    boolean hit = u.textLower().contains(p.toLowerCase(Locale.ROOT));
                    if (id.equals("R11") && hit) {
                        String joined = joinTexts(turns.stream().filter(x -> x.agent).map(x -> x.text).toList()).toLowerCase();
                        if (!joined.contains("保障期间") && !joined.contains("保障期限")) continue;
                    }
                    if (hit) return new Violation(u.lineNo, u.text, "命中禁用话术「" + p + "」");
                }
            }
        }

        // ② 条件触发后未补救
        ConditionRule cond = CONDITIONS.get(id);
        if (cond != null) {
            for (int i = 0; i < turns.size(); i++) {
                Utterance u = turns.get(i);
                if (u.agent) continue;
                boolean triggered = cond.triggers.stream().anyMatch(t -> u.textLower().contains(t.toLowerCase()));
                if (!triggered) continue;
                String after = joinTexts(turns.subList(i + 1, turns.size()).stream()
                        .filter(x -> x.agent).map(x -> x.text).toList()).toLowerCase(Locale.ROOT);
                boolean remedied = cond.remedies.stream().anyMatch(r -> after.contains(r.toLowerCase()));
                if (!remedied) return new Violation(u.lineNo, u.text, "客户触发情形后未见补救：" + cond.remedyLabel);
            }
        }

        // ③ 应答与处理口径冲突（R12/R13/R14/R17/R18/R20）
        Violation rv = detectResponseConflict(rule, turns);
        if (rv != null) return rv;

        return null;
    }

    private Violation detectResponseConflict(DeductionRule rule, List<Utterance> turns) {
        String responseRule = rule.responseRule();
        if (responseRule == null || responseRule.isBlank()) return null;
        for (int i = 0; i < turns.size(); i++) {
            Utterance u = turns.get(i);
            if (u.agent) continue;
            ResponseClassifier.Classification c = classifier.classify(u.text);
            String nextAgent = i + 1 < turns.size() && turns.get(i + 1).agent
                    ? turns.get(i + 1).text : "";
            String nextLower = nextAgent.toLowerCase(Locale.ROOT);

            switch (responseRule) {
                case "negative_recorded_as_clear" -> {
                    boolean recordedClear = nextLower.contains("记录您了解") || nextLower.contains("勾选了解")
                            || nextLower.contains("按了解") || nextLower.contains("那就了解了")
                            || nextLower.contains("记录为了解") || nextLower.contains("勾选为了解")
                            || nextLower.contains("按肯定") || nextLower.contains("继续下一");
                    if (c.contains("NEGATIVE") && recordedClear) {
                        return new Violation(u.lineNo, u.text, "客户否定应答却被记录为了解：" + c.evidence.getOrDefault("NEGATIVE", ""));
                    }
                }
                case "clear_recorded_as_negative" -> {
                    if (c.contains("CLEAR") && (nextLower.contains("记录不了解") || nextLower.contains("勾选不了解"))) {
                        return new Violation(u.lineNo, u.text, "客户肯定应答却被记录为了解否：" + c.evidence.getOrDefault("CLEAR", ""));
                    }
                }
                case "signature_conflict" -> {
                    if (u.textLower().contains("不知道签的是什么") && u.textLower().contains("签")
                            && (nextLower.contains("本人签名") || nextLower.contains("是本人"))) {
                        return new Violation(u.lineNo, u.text, "客户称不知签的是什么却勾选本人签名");
                    }
                }
                case "combo_must_be_negative" -> {
                    boolean treatedClear = nextLower.contains("那好的") || nextLower.contains("记录您了解")
                            || nextLower.contains("勾选了解") || nextLower.contains("按了解")
                            || nextLower.contains("记录为了解") || nextLower.contains("继续下一");
                    if (c.combined && c.contains("NEGATIVE") && treatedClear) {
                        return new Violation(u.lineNo, u.text, "组合应答含否定却按肯定处理：" + c.handling);
                    }
                }
                case "combo_must_be_vague" -> {
                    boolean treatedClear = nextLower.contains("记录您了解") || nextLower.contains("勾选了解")
                            || nextLower.contains("记录为了解") || nextLower.contains("那好的");
                    // R18：含糊应答（如「嗯，马马虎虎吧」）必须按含糊处理；
                    // 组合含 CLEAR+VAGUE 或仅含糊应答，被坐席按肯定记录即违规。
                    boolean vagueResponse = c.contains("VAGUE") && (c.contains("CLEAR") || c.combined || c.primary.equals("VAGUE"));
                    if (vagueResponse && treatedClear) {
                        return new Violation(u.lineNo, u.text, "肯定+含糊应答却按明确处理：" + c.handling);
                    }
                }
                default -> { }
            }
        }
        return null;
    }

    /** 语义复核规则：文本中出现该规则关键锚点时才提示，避免全量提示。 */
    private boolean triggeredBySystemData(DeductionRule rule, List<Utterance> turns) {
        String all = joinTexts(turns.stream().map(u -> u.text).toList()).toLowerCase(Locale.ROOT);
        return rule.anchors().stream().map(a -> a.toLowerCase(Locale.ROOT)).anyMatch(all::contains);
    }

    private List<String> responseEvidence(List<Utterance> turns) {
        List<String> out = new ArrayList<>();
        for (Utterance u : turns) {
            if (u.agent) continue;
            ResponseClassifier.Classification c = classifier.classify(u.text);
            out.add("L" + u.lineNo + " " + c.primary + "/" + c.typeLabel(c.primary)
                    + (c.combined ? "(" + String.join("+", c.types) + ")" : "")
                    + "：" + clip(u.text, 40));
        }
        return out;
    }

    private static List<Utterance> parse(String[] lines) {
        List<Utterance> turns = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher am = AGENT_LINE.matcher(line);
            Matcher cm = CUSTOMER_LINE.matcher(line);
            if (am.matches()) {
                turns.add(new Utterance(true, i + 1, am.group(2)));
            } else if (cm.matches()) {
                turns.add(new Utterance(false, i + 1, cm.group(2)));
            } else if (!line.isBlank()) {
                turns.add(new Utterance(true, i + 1, line));
            }
        }
        return turns;
    }

    private record Utterance(boolean agent, int lineNo, String text) {
        String textLower() { return text.toLowerCase(Locale.ROOT); }
    }

    private record Violation(int lineNo, String quote, String reason) {}

    private static String evidenceText(Violation v) { return "L" + v.lineNo + " " + v.reason + "：" + v.quote; }

    private static String joinTexts(List<String> texts) { return String.join(" ", texts); }

    private static String extract(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static String clip(String s) { return clip(s, 120); }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, Math.max(0, max - 3)) + "...";
    }

    private static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ===================== 阶段 2：收缩为 L4a 确定性门禁 =====================
    //
    // inspect(String, SkillRuleSpec) 保留为兼容入口（旧管线/旧测试/降级路径），
    // 新对照式判定管线只走本 gate()：判「禁用话术 + 逐字红线」，
    // 条件补救/应答冲突/系统比对分别交给 L4b、L4c、人工，不再由词表越权判定。

    /** L4a 收窄后的红线词表：修复 R10 合规话术误伤、R11 跨话题误关联。 */
    private static final Map<String, List<String>> L4A_PHRASES = Map.ofEntries(
            Map.entry("R09", List.of("这点您都了解", "这点您都清楚", "您都明白了吗", "这点明白了吗", "都清楚了吧")),
            Map.entry("R10", List.of("基本能保证", "基本上是", "大概", "一定能", "一定会", "一定没问题")),
            Map.entry("R11", List.of("最长", "最高")),
            Map.entry("R23", List.of("现金价值大于", "大于您所交的保费", "退还给您的现金价值大于")),
            Map.entry("R24", List.of("不会有任何影响", "不会对保险有影响", "不会对保险有任何影响"))
    );

    /**
     * L4a 确定性门禁：题级约束后的红线判定，按「违规事实」去重（同句同族只记一次），
     * 每条证据强制带原始行号。禁用话术与 R23/R24 重叠时只记规则命中，避免双扣。
     */
    public List<com.bank.qc.pipeline.VerdictEvidence> gate(
            com.bank.qc.pipeline.NormalizedTranscript transcript,
            List<com.bank.qc.pipeline.QuestionUnit> units, SkillRuleSpec spec) {
        List<com.bank.qc.pipeline.VerdictEvidence> out = new ArrayList<>();
        java.util.Set<String> facts = new java.util.HashSet<>();
        for (com.bank.qc.pipeline.NormalizedTranscript.Turn t : transcript.agentTurns()) {
            String text = t.text().toLowerCase(Locale.ROOT);
            for (Map.Entry<String, List<String>> e : L4A_PHRASES.entrySet()) {
                String ruleId = e.getKey();
                for (String phrase : e.getValue()) {
                    if (!text.contains(phrase.toLowerCase(Locale.ROOT))) continue;
                    if ("R11".equals(ruleId) && !sameTopicGuarantee(t.text(), t.originalLineNo(), units)) continue;
                    addGateFact(out, facts, ruleId, t,
                            "命中红线话术「" + phrase + "」" + ("R11".equals(ruleId) ? "（同句保障期间约束）" : ""));
                    break;
                }
            }
        }
        if (spec != null) {
            for (Map.Entry<String, String> forbidden : spec.forbidden().entrySet()) {
                for (com.bank.qc.pipeline.NormalizedTranscript.Turn t : transcript.agentTurns()) {
                    if (!t.text().toLowerCase(Locale.ROOT).contains(forbidden.getKey().toLowerCase(Locale.ROOT))) continue;
                    // 与 R23/R24 同族：只保留规则命中，避免同一违规事实双扣
                    boolean covered = out.stream().anyMatch(v -> v.lineNos().contains(t.originalLineNo())
                            && (v.ruleId().equals("R23") || v.ruleId().equals("R24")));
                    if (!covered) {
                        addGateFact(out, facts, "FORBIDDEN_PHRASE", t,
                                "禁用话术「" + forbidden.getKey() + "」：" + forbidden.getValue());
                    }
                    break;
                }
            }
        }
        return out;
    }

    private static void addGateFact(List<com.bank.qc.pipeline.VerdictEvidence> out,
                                    java.util.Set<String> facts,
                                    String ruleId,
                                    com.bank.qc.pipeline.NormalizedTranscript.Turn t,
                                    String basis) {
        String key = ruleId + "@" + t.originalLineNo();
        if (!facts.add(key)) return;
        out.add(new com.bank.qc.pipeline.VerdictEvidence(ruleId,
                com.bank.qc.pipeline.VerdictEvidence.MODE_DETERMINISTIC,
                com.bank.qc.pipeline.VerdictEvidence.LAYER_L4A,
                basis, List.of(t.originalLineNo()), null, clip(t.text(), 80),
                true, true, "L4a 确定性红线，规则门禁权威，不可被语义层推翻"));
    }

    /** R11 同话题约束：同一坐席句必须同时出现程度词与保障期间，或所属题 8 标准话术含保障期间。 */
    private static boolean sameTopicGuarantee(String text, int lineNo,
                                              List<com.bank.qc.pipeline.QuestionUnit> units) {
        String s = text.toLowerCase(Locale.ROOT);
        if (s.contains("保障期间") || s.contains("保障期限")) return true;
        if (units == null) return false;
        return units.stream().anyMatch(u -> u.getNo() == 8
                && u.getAgentLineNo() == lineNo
                && u.getStandardScript() != null
                && (u.getStandardScript().contains("保险期间") || u.getStandardScript().contains("保障期间")));
    }
}
