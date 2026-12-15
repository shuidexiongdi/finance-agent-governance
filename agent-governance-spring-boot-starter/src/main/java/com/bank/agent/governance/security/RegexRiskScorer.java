package com.bank.agent.governance.security;

import com.bank.agent.governance.audit.AuditLogger;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 默认风险打分器：正则词典 + 分数升级。
 * 命中多条规则时取最高动作（BLOCK > WARN > PASS）。
 */
public class RegexRiskScorer implements RiskScorer {

    @Override
    public SecurityPolicy.Decision evaluate(String input, SecurityPolicy policy) {
        if (input == null || input.isBlank()) {
            return SecurityPolicy.Decision.pass();
        }
        String normalized = normalize(input);
        List<Matched> matched = new ArrayList<>();
        for (SecurityPolicy.Rule rule : policy.getRules()) {
            if (!rule.enabled()) {
                continue;
            }
            try {
                Pattern pattern = Pattern.compile(rule.pattern(),
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                Matcher matcher = pattern.matcher(normalized);
                if (matcher.find()) {
                    matched.add(new Matched(rule, matcher.group()));
                }
            } catch (Exception e) {
                // 单条坏规则不应阻断全部输入，按 fail-open 语义跳过并留待配置治理告警
                continue;
            }
        }
        if (matched.isEmpty()) {
            return SecurityPolicy.Decision.pass();
        }

        matched.sort((a, b) -> Double.compare(b.rule().score(), a.rule().score()));
        Matched top = matched.get(0);
        SecurityAction action = top.rule().action();
        if (action == null) {
            action = top.rule().score() >= policy.getBlockThreshold() ? SecurityAction.BLOCK
                    : top.rule().score() >= policy.getWarnThreshold() ? SecurityAction.WARN
                    : policy.getDefaultAction();
        }
        return new SecurityPolicy.Decision(
                action,
                top.rule().id(),
                top.rule().category(),
                top.rule().description(),
                top.rule().score(),
                AuditLogger.digest(top.literal()));
    }

    /** 归一化：小写、去零宽字符、折叠空白，降低简单绕过成功率。 */
    private static String normalize(String value) {
        return value.replaceAll("[\\u200B-\\u200D\\uFEFF]", "")
                .replaceAll("\\s+", " ")
                .trim()
                .toLowerCase(java.util.Locale.ROOT);
    }

    private record Matched(SecurityPolicy.Rule rule, String literal) {}
}
