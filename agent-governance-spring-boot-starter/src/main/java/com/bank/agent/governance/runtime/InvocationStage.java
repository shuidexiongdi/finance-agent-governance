package com.bank.agent.governance.runtime;

/** 统一执行管线的标准阶段，序值即 Hook 默认顺序。 */
public enum InvocationStage {
    INPUT_SECURITY(100),
    PREFLIGHT(200),
    OBSERVABILITY(300),
    INTENT(400),
    ACL(500),
    TOOL(600),
    EVAL(700),
    MEMORY(800),
    METRICS(900),
    AUDIT(950);

    private final int order;

    InvocationStage(int order) {
        this.order = order;
    }

    public int order() {
        return order;
    }
}
