package com.bank.agent.governance.runtime.hook;

import com.bank.agent.governance.common.RiskLevel;
import com.bank.agent.governance.observability.LayerType;
import com.bank.agent.governance.observability.MetricsRegistry;
import com.bank.agent.governance.runtime.InvocationContext;
import com.bank.agent.governance.runtime.InvocationHook;
import com.bank.agent.governance.runtime.InvocationStage;
import com.bank.agent.governance.security.InputSecurityException;

/**
 * presentation（结果呈现）层指标 Hook。
 * 在管线终态读取业务侧写入的 verdict（decision）、risk、HITL 标记与阻断状态，记录：
 * - response.count / response.duration：呈现次数与端到端耗时
 * - decision.count：最终判定分布（pass/fail/rejected/denied…）
 * - hitl.count：需人工复核的呈现（高风险或业务侧标记 presentation.hitl=true）
 * - blocked.count：被阻断的呈现（含输入安全拦截）
 *
 * <p>skipWhenBlocked=false：被前置 Hook 阻断的请求同样是一种呈现结果，必须闭合。</p>
 */
public class PresentationMetricsHook implements InvocationHook {

    /** 业务侧可用该 attribute 显式标记本次呈现需要人工复核。 */
    public static final String HITL_ATTRIBUTE = "presentation.hitl";

    private final MetricsRegistry metrics;

    public PresentationMetricsHook(MetricsRegistry metrics) {
        this.metrics = metrics;
    }

    @Override
    public String name() {
        return "presentation-metrics";
    }

    @Override
    public int order() {
        // 排在 audit 之后，读取终态已写入的 decision/risk/value
        return InvocationStage.AUDIT.order() + 20;
    }

    @Override
    public boolean skipWhenBlocked() {
        return false;
    }

    @Override
    public void after(InvocationContext context) {
        record(context, !context.isBlocked() && context.getError() == null, null);
    }

    @Override
    public void onError(InvocationContext context, Throwable error) {
        record(context, false, error);
    }

    private void record(InvocationContext context, boolean success, Throwable error) {
        String scenario = context.getScenario();
        String decision = context.getDecision();
        boolean blocked = context.isBlocked() || error instanceof InputSecurityException;
        if (error instanceof InputSecurityException) {
            decision = "REJECTED";
        }
        if (decision == null) {
            decision = "UNKNOWN";
        }

        // 1) 呈现次数与端到端耗时
        metrics.record(LayerType.PRESENTATION, "response", scenario,
                context.latencyMs(), success, null);

        // 2) 最终判定分布
        metrics.recordDecision(LayerType.PRESENTATION, decision, scenario, success);

        // 3) HITL 呈现：高风险或业务侧显式标记
        boolean hitl = Boolean.TRUE.equals(context.getAttribute(HITL_ATTRIBUTE, Boolean.class))
                || context.getRisk().atLeast(RiskLevel.HIGH);
        if (hitl) {
            metrics.record(LayerType.PRESENTATION, "hitl", scenario, 0L, true, null);
        }

        // 4) 阻断呈现
        if (blocked) {
            String reason = context.getBlockReason() != null
                    ? context.getBlockReason()
                    : (error instanceof InputSecurityException ? "input_security" : "unknown");
            metrics.recordBlocked(LayerType.PRESENTATION, reason, scenario);
        }
    }
}
