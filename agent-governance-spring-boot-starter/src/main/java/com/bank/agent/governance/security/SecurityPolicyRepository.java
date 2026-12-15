package com.bank.agent.governance.security;

/** 输入安全策略仓储。可按租户扩展覆盖。 */
public interface SecurityPolicyRepository {

    SecurityPolicy current(String tenantId);
}
