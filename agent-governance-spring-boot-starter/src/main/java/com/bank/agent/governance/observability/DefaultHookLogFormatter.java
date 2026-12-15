package com.bank.agent.governance.observability;

import com.bank.agent.governance.runtime.InvocationContext;

import java.util.LinkedHashMap;
import java.util.Map;

/** 默认 Hook 事件提取：只取标识、阶段耗时和摘要，不取原始文本。 */
public class DefaultHookLogFormatter implements HookLogFormatter {

    @Override
    public Map<String, Object> format(String stage, InvocationContext context, Throwable error) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stage", stage);
        out.put("agentId", context.getAgentId());
        out.put("scenario", context.getScenario());
        out.put("skillId", context.getSkillId());
        out.put("intentId", context.getIntentId());
        out.put("blocked", context.isBlocked());
        out.put("stageTimingsMs", context.getStageTimingsMs());
        if (error != null) {
            out.put("errorType", error.getClass().getSimpleName());
            out.put("errorMessage", error.getMessage());
        }
        return out;
    }
}
