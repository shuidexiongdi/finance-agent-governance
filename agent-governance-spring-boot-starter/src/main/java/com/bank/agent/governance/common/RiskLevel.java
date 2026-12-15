package com.bank.agent.governance.common;

/**
 * 风险分级：低/中风险共享底座逻辑隔离；高风险独立实例 + 强制人工终审。
 */
public enum RiskLevel {
    LOW(1),
    MEDIUM(2),
    HIGH(3);

    private final int weight;

    RiskLevel(int weight) {
        this.weight = weight;
    }

    public int weight() {
        return weight;
    }

    public boolean atLeast(RiskLevel other) {
        return this.weight >= other.weight;
    }
}
