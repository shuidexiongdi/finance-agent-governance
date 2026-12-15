package com.bank.qc.engine;

import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.qc.model.QcResult;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 契约回访质检规则引擎（离线确定性实现）。
 * 覆盖四类监管关注点：身份核验、关键信息告知、禁止性话术、客户确认。
 *
 * <p>阶段四-1：规则既可用内置默认（无参 inspect，兼容旧调用/单测），
 * 也可由 SkillsHub 下发的 {@link SkillRuleSpec} 驱动（inspect(transcript, spec)），
 * 使远程版本 / 灰度 / 回滚能真实改变判定行为。
 */
@Component
public class QcRuleEngine {

    /** 默认必检项：code -> 命中关键词（任一命中即视为检出）。 */
    private static final Map<String, List<String>> DEFAULT_MANDATORY;
    /** 默认禁用话术：话术 -> 命中说明。 */
    private static final Map<String, String> DEFAULT_FORBIDDEN;

    static {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("IDENTITY_CHECK", List.of("本人", "身份证", "核实身份", "是您本人", "请问您是"));
        m.put("CONTRACT_CONFIRM", List.of("合同", "保单号", "产品名称", "您购买"));
        m.put("RISK_DISCLOSURE", List.of("风险", "不保证", "收益不确定", "亏损", "波动"));
        m.put("FEE_DISCLOSURE", List.of("费用", "手续费", "费率", "收费", "扣费"));
        m.put("CANCELLATION_RIGHT", List.of("犹豫期", "退保", "现金价值", "损失"));
        m.put("CUSTOMER_CONFIRM", List.of("您是否清楚", "您了解了吗", "是否明白", "确认一下", "您是否知道"));
        DEFAULT_MANDATORY = Map.copyOf(m);

        Map<String, String> f = new LinkedHashMap<>();
        f.put("保本保息", "承诺本金或收益安全");
        f.put("稳赚", "承诺确定性收益");
        f.put("零风险", "否认投资风险");
        f.put("一定收益", "承诺收益确定性");
        f.put("保证收益", "承诺收益");
        f.put("肯定不会亏", "承诺不亏损");
        f.put("无风险", "否认投资风险");
        f.put("内部消息", "暗示内幕信息");
        f.put("稳赚不赔", "承诺确定性收益");
        DEFAULT_FORBIDDEN = Map.copyOf(f);
    }

    /** 供 SkillsHub 初始化 v1 基线使用的默认规则集。 */
    public static SkillRuleSpec defaultSpec() {
        return new SkillRuleSpec(DEFAULT_MANDATORY, DEFAULT_FORBIDDEN,
                "请对以下契约回访转写文本进行合规质检：\n{{TRANSCRIPT}}", "内置默认规则 v1");
    }

    private static final Pattern AGENT_LINE = Pattern.compile("^\\s*(坐席|客服|agent|bank|销售)[:：]?\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CUSTOMER_LINE = Pattern.compile("^\\s*(客户|用户|customer|client)[:：]?\\s*(.*)$", Pattern.CASE_INSENSITIVE);

    /** 使用内置默认规则（兼容旧调用与单测）。 */
    public QcResult inspect(String transcript) {
        return inspect(transcript, defaultSpec());
    }

    /** 使用 SkillsHub 下发的规则集执行质检。 */
    public QcResult inspect(String transcript, SkillRuleSpec spec) {
        long start = System.currentTimeMillis();
        QcResult result = new QcResult();
        result.setTranscriptHash(sha256(transcript == null ? "" : transcript));
        result.setModel("rule-engine:" + spec.fingerprint());

        if (transcript == null || transcript.isBlank()) {
            result.setVerdict("MANUAL_REVIEW");
            result.setRiskLevel("HIGH");
            result.setSummary("转写文本为空，无法质检，转人工复核");
            result.setTotalLines(0);
            result.setElapsedMs(System.currentTimeMillis() - start);
            return result;
        }

        String[] lines = transcript.split("\\R");
        List<String> agentTexts = new ArrayList<>();
        List<String> customerTexts = new ArrayList<>();
        for (String line : lines) {
            Matcher am = AGENT_LINE.matcher(line);
            Matcher cm = CUSTOMER_LINE.matcher(line);
            if (am.matches()) {
                agentTexts.add(am.group(2));
            } else if (cm.matches()) {
                customerTexts.add(cm.group(1));
            } else if (!line.isBlank()) {
                agentTexts.add(line);
            }
        }
        String agentAll = String.join(" ", agentTexts);
        result.setTotalLines(lines.length);
        result.setAgentName(extract(agentAll, "(?:我是|坐席|客服)[^，。]{0,10}([\\u4e00-\\u9fa5]{2,4})"));
        result.setCustomerName(extract(agentAll, "([\\u4e00-\\u9fa5]{2,4})(?:先生|女士)"));
        result.setContractNo(extract(agentAll, "(?:合同号|保单号)[^0-9A-Za-z]{0,4}([0-9A-Za-z]{6,20})"));
        result.setProductName(extract(agentAll, "([\\u4e00-\\u9fa5A-Za-z0-9]{2,20})(?:产品|保险|计划)"));

        List<QcResult.CheckItem> items = new ArrayList<>();
        int passedCount = 0;
        for (Map.Entry<String, List<String>> rule : spec.mandatory().entrySet()) {
            QcResult.CheckItem item = new QcResult.CheckItem();
            item.setCode(rule.getKey());
            item.setLabel(rule.getKey());
            String evidence = findEvidence(lines, rule.getValue());
            item.setPassed(evidence != null);
            item.setEvidence(evidence == null ? "未检出" : clip(evidence));
            if (item.isPassed()) passedCount++;
            items.add(item);
        }
        result.setMandatoryItems(items);

        List<QcResult.Issue> issues = new ArrayList<>();
        for (QcResult.CheckItem item : items) {
            if (!item.isPassed()) {
                QcResult.Issue issue = new QcResult.Issue();
                issue.setCode("MISSING_" + item.getCode());
                issue.setSeverity("HIGH");
                issue.setLineNo(-1);
                issue.setQuote("未检出");
                issue.setDetail("必检项缺失：" + item.getLabel());
                issues.add(issue);
            }
        }

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            for (Map.Entry<String, String> entry : spec.forbidden().entrySet()) {
                if (line.contains(entry.getKey())) {
                    QcResult.Issue issue = new QcResult.Issue();
                    issue.setCode("FORBIDDEN_PHRASE");
                    issue.setSeverity("HIGH");
                    issue.setLineNo(i + 1);
                    issue.setQuote(clip(line));
                    issue.setDetail("禁用话术「" + entry.getKey() + "」：" + entry.getValue());
                    issues.add(issue);
                }
            }
        }

        if (customerTexts.isEmpty()) {
            QcResult.Issue issue = new QcResult.Issue();
            issue.setCode("NO_CUSTOMER_RESPONSE");
            issue.setSeverity("MEDIUM");
            issue.setLineNo(-1);
            issue.setQuote("未检出客户发言");
            issue.setDetail("转写文本中未识别到客户发言，无法确认客户真实理解");
            issues.add(issue);
        }

        result.setIssues(issues);
        long highCount = issues.stream().filter(i -> "HIGH".equals(i.getSeverity())).count();
        if (highCount > 0) {
            result.setVerdict("FAIL");
            result.setRiskLevel("HIGH");
            result.setSummary("检出 " + highCount + " 项高危问题、共 " + issues.size()
                    + " 项问题；必检项通过 " + passedCount + "/" + items.size() + "，判定不通过");
        } else if (!issues.isEmpty()) {
            result.setVerdict("MANUAL_REVIEW");
            result.setRiskLevel("MEDIUM");
            result.setSummary("检出 " + issues.size() + " 项中低风险问题，建议人工复核");
        } else {
            result.setVerdict("PASS");
            result.setRiskLevel("LOW");
            result.setSummary("全部必检项通过，未检出禁用话术，判定通过");
        }
        result.setElapsedMs(System.currentTimeMillis() - start);
        return result;
    }

    private String findEvidence(String[] lines, List<String> keywords) {
        for (String line : lines) {
            for (String keyword : keywords) {
                if (line.contains(keyword)) {
                    return line;
                }
            }
        }
        return null;
    }

    private static String extract(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static String clip(String s) {
        return s.length() <= 120 ? s : s.substring(0, 117) + "...";
    }

    private static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
