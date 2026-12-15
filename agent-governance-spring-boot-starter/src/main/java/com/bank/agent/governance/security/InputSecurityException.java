package com.bank.agent.governance.security;

import com.bank.agent.governance.common.GovernanceException;

/** 输入安全检查未通过；携带决策细节供上层转换为业务拒绝结果。 */
public class InputSecurityException extends GovernanceException {

    private final SecurityPolicy.Decision decision;

    public InputSecurityException(SecurityPolicy.Decision decision) {
        super("输入安全检查未通过: " + (decision == null ? "unknown" : decision.ruleId()));
        this.decision = decision;
    }

    public SecurityPolicy.Decision decision() {
        return decision;
    }
}
