package com.bank.agent.governance.observability;

/** FinXScope 六层指标体系对应的层级。 */
public enum LayerType {
    ACCESS("access"),
    PRESENTATION("presentation"),
    INTENT("intent"),
    EXECUTION("execution"),
    TOOL("tool"),
    KNOWLEDGE("knowledge");

    private final String tag;

    LayerType(String tag) {
        this.tag = tag;
    }

    public String tag() {
        return tag;
    }
}
