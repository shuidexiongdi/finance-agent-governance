package com.bank.agent.governance.runtime.hook;

import com.bank.agent.governance.observability.LayerType;
import com.bank.agent.governance.observability.MetricsRegistry;
import com.bank.agent.governance.runtime.InvocationContext;
import com.bank.agent.governance.runtime.InvocationHook;
import com.bank.agent.governance.runtime.InvocationStage;

import java.util.Map;

/** 执行层指标 Hook。before 未执行时 after/onError 不会误减活跃计数。 */
public class MetricsHook implements InvocationHook {

    private static final String EVENT = "invocation";
    private static final String ACTIVE_KEY = "metrics.active.invocation";

    private final MetricsRegistry metrics;

    public MetricsHook(MetricsRegistry metrics) {
        this.metrics = metrics;
    }

    @Override
    public String name() {
        return "metrics";
    }

    @Override
    public int order() {
        return InvocationStage.METRICS.order();
    }

    @Override
    public boolean skipWhenBlocked() {
        return false;
    }

    @Override
    public void before(InvocationContext context) {
        if (context.getAttribute(ACTIVE_KEY, Boolean.class) == null) {
            context.setAttribute(ACTIVE_KEY, true);
            metrics.active(LayerType.EXECUTION, EVENT, 1);
        }
    }

    @Override
    public void after(InvocationContext context) {
        closeActive(context);
        metrics.record(LayerType.EXECUTION, EVENT, context.getScenario(),
                context.latencyMs(), !context.isBlocked(), Map.of());
    }

    @Override
    public void onError(InvocationContext context, Throwable error) {
        closeActive(context);
        metrics.record(LayerType.EXECUTION, EVENT, context.getScenario(),
                context.latencyMs(), false, Map.of("errorCode", error.getClass().getSimpleName()));
    }

    private void closeActive(InvocationContext context) {
        if (Boolean.TRUE.equals(context.getAttribute(ACTIVE_KEY, Boolean.class))) {
            context.setAttribute(ACTIVE_KEY, false);
            metrics.active(LayerType.EXECUTION, EVENT, -1);
        }
    }
}
