package com.bank.agent.governance.runtime.hook;

import com.bank.agent.governance.observability.LayerType;
import com.bank.agent.governance.observability.MetricsRegistry;
import com.bank.agent.governance.runtime.InvocationContext;
import com.bank.agent.governance.runtime.InvocationHook;
import com.bank.agent.governance.runtime.InvocationStage;
import com.bank.agent.governance.security.InputSecurityException;

import java.util.Map;

/**
 * 六层指标体系埋点 Hook。当前落地 execution 层的分阶段指标：
 * - stage.count / stage.duration：按 INPUT_SECURITY/INTENT/ACL/LLM/TOOL/SUMMARY 等阶段
 * - blocked.count：输入安全或治理前置阻断
 * - decision.count：调用最终决策
 *
 * <p>其他五层（access/presentation/intent/tool/knowledge）可在本 Hook 之后按需新增埋点，
 * 或在各自层的入口直接调用 MetricsRegistry 的同名方法，命名与标签体系保持一致。</p>
 */
public class LayerMetricsHook implements InvocationHook {

    private final MetricsRegistry metrics;

    public LayerMetricsHook(MetricsRegistry metrics) {
        this.metrics = metrics;
    }

    @Override
    public String name() {
        return "layer-metrics";
    }

    @Override
    public int order() {
        return InvocationStage.METRICS.order();
    }

    @Override
    public boolean skipWhenBlocked() {
        // 阻断链路也需要指标闭合
        return false;
    }

    @Override
    public void after(InvocationContext context) {
        record(context, true, null);
    }

    @Override
    public void onError(InvocationContext context, Throwable error) {
        record(context, false, error);
    }

    private void record(InvocationContext context, boolean success, Throwable error) {
        String scenario = context.getScenario();

        // 1) execution 层：各阶段耗时与计数
        for (Map.Entry<String, Long> entry : context.getStageTimingsMs().entrySet()) {
            metrics.recordStage(LayerType.EXECUTION, entry.getKey(), scenario, entry.getValue(), success);
        }

        // 2) execution 层：阻断计数。输入安全通过抛异常阻断，可能是 onError 路径且未 markBlocked，
        //    这里兼容两种阻断表达：显式 markBlocked 或 InputSecurityException。
        boolean blocked = context.isBlocked() || error instanceof InputSecurityException;
        if (blocked) {
            String reason = context.getBlockReason() != null
                    ? context.getBlockReason()
                    : (error instanceof InputSecurityException ? "input_security" : "unknown");
            metrics.recordBlocked(LayerType.EXECUTION, reason, scenario);
        }

        // 3) execution 层：决策计数（含成功/失败维度）
        String decision = context.getDecision() == null ? "UNKNOWN" : context.getDecision();
        if (error instanceof InputSecurityException) {
            decision = "REJECTED";
        }
        metrics.recordDecision(LayerType.EXECUTION, decision, scenario, success);
    }
}
