package com.bank.agent.governance.intent;

import java.util.Map;

/**
 * 一次路由的结果，decisionPath 直接写入审计日志，满足"推理路径留痕"要求。
 */
public record IntentRoute(
        IntentDefinition intent,
        String normalizedQuery,
        String matchedPattern,
        Map<String, String> entities,
        String decisionPath,
        boolean fromLlm) {

    public static IntentRoute unmatched(String normalizedQuery, Map<String, String> entities) {
        return new IntentRoute(null, normalizedQuery, null, entities,
                "rewrite -> ner -> intent-tree(miss) -> llm-plan(absent) -> reject", false);
    }

    public boolean matched() {
        return intent != null;
    }
}
