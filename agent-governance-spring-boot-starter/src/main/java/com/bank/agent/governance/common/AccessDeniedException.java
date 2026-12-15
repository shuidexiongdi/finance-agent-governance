package com.bank.agent.governance.common;

/** 越权调用技能，拦截后抛出；调用方应转为拒答而非继续重试。 */
public class AccessDeniedException extends GovernanceException {
    public AccessDeniedException(String message) {
        super(message);
    }
}
