package com.bank.agent.governance.security;

import java.util.ArrayList;
import java.util.List;

/**
 * 输入安全策略。可从配置中心热更新（ConfigVersionRegistry 的 security-policy key），
 * 未配置时使用 GovernanceProperties 中的默认规则。
 */
public class SecurityPolicy {

    private String version = "default";
    private boolean enabled = true;
    /** 检测异常时是否放行；生产高风险场景应设 false（fail-close）。 */
    private boolean failOpen = true;
    private SecurityAction defaultAction = SecurityAction.WARN;
    private double warnThreshold = 0.4;
    private double blockThreshold = 0.8;
    private List<Rule> rules = new ArrayList<>();

    public SecurityPolicy() {
    }

    public SecurityPolicy(String version, boolean enabled, boolean failOpen,
                          SecurityAction defaultAction, double warnThreshold,
                          double blockThreshold, List<Rule> rules) {
        this.version = version;
        this.enabled = enabled;
        this.failOpen = failOpen;
        this.defaultAction = defaultAction;
        this.warnThreshold = warnThreshold;
        this.blockThreshold = blockThreshold;
        this.rules = rules == null ? new ArrayList<>() : new ArrayList<>(rules);
    }

    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isFailOpen() { return failOpen; }
    public void setFailOpen(boolean failOpen) { this.failOpen = failOpen; }
    public SecurityAction getDefaultAction() { return defaultAction; }
    public void setDefaultAction(SecurityAction defaultAction) { this.defaultAction = defaultAction; }
    public double getWarnThreshold() { return warnThreshold; }
    public void setWarnThreshold(double warnThreshold) { this.warnThreshold = warnThreshold; }
    public double getBlockThreshold() { return blockThreshold; }
    public void setBlockThreshold(double blockThreshold) { this.blockThreshold = blockThreshold; }
    public List<Rule> getRules() { return rules; }
    public void setRules(List<Rule> rules) { this.rules = rules == null ? new ArrayList<>() : new ArrayList<>(rules); }

    /** 单条检测规则。pattern 为正则表达式，大小写不敏感。 */
    public record Rule(
            String id,
            String category,
            String pattern,
            SecurityAction action,
            double score,
            String description,
            boolean enabled) {

        public Rule {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("security rule id 不能为空");
            }
            if (pattern == null || pattern.isBlank()) {
                throw new IllegalArgumentException("security rule pattern 不能为空: " + id);
            }
        }
    }

    /** 一次检测的结论，只保留规则 id 与摘要，不保留原文。 */
    public record Decision(
            SecurityAction action,
            String ruleId,
            String category,
            String message,
            double score,
            String matchedDigest) {

        public static Decision pass() {
            return new Decision(SecurityAction.PASS, null, null, "输入安全检查通过", 0.0, null);
        }

        public static Decision failOpen(String reason) {
            return new Decision(SecurityAction.PASS, "SEC_FAIL_OPEN", "SYSTEM",
                    "输入安全检测异常，按 fail-open 放行: " + reason, 0.0, null);
        }

        public static Decision failClose(String reason) {
            return new Decision(SecurityAction.BLOCK, "SEC_FAIL_CLOSE", "SYSTEM",
                    "输入安全检测异常，按 fail-close 阻断: " + reason, 1.0, null);
        }

        public boolean blocked() {
            return action != null && action.blocked();
        }

        public boolean warned() {
            return action != null && action.warned();
        }
    }
}
