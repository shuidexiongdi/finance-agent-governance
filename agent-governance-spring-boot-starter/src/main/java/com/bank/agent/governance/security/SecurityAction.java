package com.bank.agent.governance.security;

/** 输入安全处置动作。 */
public enum SecurityAction {
    PASS,
    WARN,
    BLOCK;

    public boolean blocked() {
        return this == BLOCK;
    }

    public boolean warned() {
        return this == WARN;
    }
}
