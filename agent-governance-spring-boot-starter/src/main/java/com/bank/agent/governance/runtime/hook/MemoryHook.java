package com.bank.agent.governance.runtime.hook;

import com.bank.agent.governance.memory.MemoryService;
import com.bank.agent.governance.memory.MemoryService.MemoryContext;
import com.bank.agent.governance.observability.BizEvent;
import com.bank.agent.governance.observability.BizLogger;
import com.bank.agent.governance.observability.LayerType;
import com.bank.agent.governance.observability.MetricsRegistry;
import com.bank.agent.governance.runtime.InvocationContext;
import com.bank.agent.governance.runtime.InvocationHook;
import com.bank.agent.governance.runtime.InvocationStage;

/**
 * 三层记忆 Hook。before 读取 STM/LTM/UserProfile 写入 context（供业务注入提示词），
 * after 记录本轮交互。knowledge 层指标 memory.write/read 在此统一落地。
 */
public class MemoryHook implements InvocationHook {

    public static final String ATTR_CONTEXT = "memory.context";

    private final BizLogger bizLogger;
    private final MetricsRegistry metrics;
    private final MemoryService memory;

    public MemoryHook(BizLogger bizLogger) {
        this(bizLogger, null, null);
    }

    public MemoryHook(BizLogger bizLogger, MetricsRegistry metrics) {
        this(bizLogger, metrics, null);
    }

    public MemoryHook(BizLogger bizLogger, MetricsRegistry metrics, MemoryService memory) {
        this.bizLogger = bizLogger;
        this.metrics = metrics;
        this.memory = memory;
    }

    @Override
    public String name() {
        return "memory";
    }

    @Override
    public int order() {
        return InvocationStage.MEMORY.order();
    }

    @Override
    public void before(InvocationContext context) {
        if (memory == null) return;
        long t0 = System.nanoTime();
        try {
            MemoryContext ctx = memory.load(context.getTenantId(), context.getUserId(),
                    context.getSessionId(), context.getQuery());
            context.setAttribute(ATTR_CONTEXT, ctx);
            recordRead(context, (System.nanoTime() - t0) / 1_000_000, true);
        } catch (Exception e) {
            recordRead(context, (System.nanoTime() - t0) / 1_000_000, false);
            logReadFailure(e);
        }
    }

    @Override
    public void after(InvocationContext context) {
        long t0 = System.nanoTime();
        if (memory != null && !context.isBlocked()) {
            try {
                String userText = context.getAttribute("transcript", String.class);
                if (userText == null) userText = context.getQuery();
                String assistantText = context.getAttribute("memory.assistant.text", String.class);
                if (assistantText == null) {
                    assistantText = context.getValue() == null ? "" : String.valueOf(context.getValue());
                }
                memory.record(context.getTenantId(), context.getUserId(), context.getSessionId(),
                        userText, assistantText, context.getTraceId());
            } catch (Exception e) {
                org.slf4j.LoggerFactory.getLogger(MemoryHook.class)
                        .warn("记忆写入失败（不影响主流程）: {}", e.getMessage());
            }
        }
        bizLogger.log(BizEvent.of(LayerType.KNOWLEDGE, "memory.write")
                .traceId(context.getTraceId())
                .spanId(context.getSpanId())
                .tenantId(context.getTenantId())
                .userId(context.getUserId())
                .sessionId(context.getSessionId())
                .scenario(context.getScenario())
                .agentId(context.getAgentId())
                .message(memory == null ? "stage1 no-op extension point" : "three-layer memory recorded"));
        if (metrics != null) {
            metrics.record(LayerType.KNOWLEDGE, "memory.write", context.getScenario(),
                    (System.nanoTime() - t0) / 1_000_000, true, null);
        }
    }

    private void recordRead(InvocationContext context, long ms, boolean success) {
        if (metrics != null) {
            metrics.record(LayerType.KNOWLEDGE, "memory.read", context.getScenario(), ms, success, null);
        }
    }

    private static void logReadFailure(Exception e) {
        org.slf4j.LoggerFactory.getLogger(MemoryHook.class)
                .warn("记忆读取失败（不影响主流程）: {}", e.getMessage());
    }
}
