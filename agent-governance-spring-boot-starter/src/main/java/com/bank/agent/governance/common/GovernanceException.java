package com.bank.agent.governance.common;

/** 治理层统一异常基类。 */
public class GovernanceException extends RuntimeException {
    public GovernanceException(String message) {
        super(message);
    }

    public GovernanceException(String message, Throwable cause) {
        super(message, cause);
    }
}
