package com.bank.agent.governance.observability;

import com.bank.agent.governance.runtime.InvocationContext;
import com.bank.agent.governance.runtime.InvocationHook;
import com.bank.agent.governance.runtime.InvocationStage;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Agent 生命周期可观测 Hook：记录入口、LLM 推理、工具执行、摘要生成、异常五个阶段。
 * 阶段耗时来自 InvocationContext 的 stage 标记，traceId/spanId 直接取上下文，
 * 因此不依赖 Servlet 线程 MDC，可跨异步线程。
 */
public class ObservabilityHook implements InvocationHook {

    private static final String STARTED_KEY = "observability.started";

    private final BizLogger bizLogger;
    private final List<HookLogFormatter> formatters;

    public ObservabilityHook(BizLogger bizLogger, List<HookLogFormatter> formatters) {
        this.bizLogger = bizLogger;
        this.formatters = formatters;
    }

    @Override
    public String name() {
        return "observability";
    }

    @Override
    public int order() {
        return InvocationStage.OBSERVABILITY.order();
    }

    @Override
    public boolean skipWhenBlocked() {
        return false;
    }

    @Override
    public void before(InvocationContext context) {
        context.setAttribute(STARTED_KEY, true);
        context.stage("ENTRY");
    }

    @Override
    public void after(InvocationContext context) {
        if (!Boolean.TRUE.equals(context.getAttribute(STARTED_KEY, Boolean.class))) {
            return;
        }
        context.stage("SUMMARY");
        context.finish();
        BizEvent event = baseEvent(context, "agent.lifecycle.completed");
        event.message("agent lifecycle completed")
                .tokens(context.getTokens());
        event.getAttributes().putAll(format("completed", context, null));
        event.getAttributes().put("stages", context.getStageTimingsMs());
        bizLogger.log(event);
    }

    @Override
    public void onError(InvocationContext context, Throwable error) {
        context.stage("ERROR");
        context.finish();
        BizEvent event = baseEvent(context, "agent.lifecycle.error");
        event.success(false)
                .errorCode(error.getClass().getSimpleName())
                .message(error.getMessage());
        event.getAttributes().putAll(format("error", context, error));
        bizLogger.log(event);
    }

    private BizEvent baseEvent(InvocationContext context, String eventName) {
        return BizEvent.of(LayerType.EXECUTION, eventName)
                .traceId(context.getTraceId())
                .spanId(context.getSpanId())
                .tenantId(context.getTenantId())
                .userId(context.getUserId())
                .sessionId(context.getSessionId())
                .scenario(context.getScenario())
                .agentId(context.getAgentId())
                .skillId(context.getSkillId())
                .toolName(context.getToolName())
                .latencyMs(context.latencyMs());
    }

    private Map<String, Object> format(String stage, InvocationContext context, Throwable error) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (HookLogFormatter formatter : formatters) {
            Map<String, Object> part = formatter.format(stage, context, error);
            if (part != null) {
                out.putAll(part);
            }
        }
        return out;
    }
}
