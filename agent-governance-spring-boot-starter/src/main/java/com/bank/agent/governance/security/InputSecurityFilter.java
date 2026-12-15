package com.bank.agent.governance.security;

import com.bank.agent.governance.audit.AuditEvent;
import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.common.RiskLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 输入安全门：在意图路由之前执行。
 * - WARN：放行但写审计；
 * - BLOCK：写审计后抛 InputSecurityException；
 * - 检测异常：按策略 fail-open / fail-close 处理。
 */
public class InputSecurityFilter {

    private static final Logger log = LoggerFactory.getLogger(InputSecurityFilter.class);

    private final SecurityPolicyRepository repository;
    private final RiskScorer scorer;
    private final AuditLogger auditLogger;

    public InputSecurityFilter(SecurityPolicyRepository repository,
                               RiskScorer scorer,
                               AuditLogger auditLogger) {
        this.repository = repository;
        this.scorer = scorer;
        this.auditLogger = auditLogger;
    }

    public SecurityPolicy.Decision check(String input, String tenantId) {
        SecurityPolicy policy = repository.current(tenantId);
        if (!policy.isEnabled()) {
            return SecurityPolicy.Decision.pass();
        }
        try {
            return scorer.evaluate(input, policy);
        } catch (Exception e) {
            log.error("输入安全检测异常 tenant={} failOpen={}", tenantId, policy.isFailOpen(), e);
            return policy.isFailOpen()
                    ? SecurityPolicy.Decision.failOpen(e.getMessage())
                    : SecurityPolicy.Decision.failClose(e.getMessage());
        }
    }

    /** 强制执行：BLOCK 抛异常，WARN 仅审计。 */
    public SecurityPolicy.Decision enforce(String input, String tenantId, String scenario) {
        SecurityPolicy.Decision decision = check(input, tenantId);
        if (decision.warned()) {
            audit("input_security_warned", input, decision, scenario, RiskLevel.MEDIUM);
        } else if (decision.blocked()) {
            audit("input_security_blocked", input, decision, scenario, RiskLevel.HIGH);
            throw new InputSecurityException(decision);
        }
        return decision;
    }

    private void audit(String action, String input, SecurityPolicy.Decision decision,
                       String scenario, RiskLevel risk) {
        auditLogger.record(AuditEvent.of(action)
                .scenario(scenario == null ? "input_security" : scenario)
                .argsDigest(AuditLogger.digest(input))
                .risk(risk)
                .decision(decision.action().name())
                .decisionPath("security[" + decision.ruleId() + "/" + decision.category()
                        + "] -> " + decision.action().name()));
    }
}
