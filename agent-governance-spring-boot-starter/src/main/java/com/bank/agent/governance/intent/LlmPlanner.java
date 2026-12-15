package com.bank.agent.governance.intent;

/**
 * 长尾问题兜底：用 LLM 基于 SKILL.md 自主规划要调用的 skill。
 * 高风险意图禁止走此路径，必须由意图树 + 确定性工作流兜底。
 */
public interface LlmPlanner {
    /**
     * @return 规划出的 skillId；返回 null 表示无法规划，应转人工/拒答
     */
    String plan(String query, java.util.Set<String> availableSkills);
}
