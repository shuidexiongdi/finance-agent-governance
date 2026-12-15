package com.bank.agent.governance.runtime;

import com.bank.agent.governance.common.GovernanceException;
import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.observability.AgentHookProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 智能体统一执行入口。所有场景应用通过本管线调用 Agent，
 * 治理能力以有序 Hook 形式注入，保证权限/审计/观测不被绕过。
 */
public class AgentInvocationPipeline {

    private static final Logger log = LoggerFactory.getLogger(AgentInvocationPipeline.class);

    @FunctionalInterface
    public interface InvocationExecutor {
        Object execute(InvocationContext context) throws Exception;
    }

    private final List<InvocationHook> hooks;
    private final GovernanceProperties.Pipeline props;

    public AgentInvocationPipeline(List<InvocationHook> hooks,
                                   ObjectProvider<AgentHookProvider> hookProvider,
                                   GovernanceProperties props) {
        List<InvocationHook> all = new ArrayList<>(hooks);
        if (hookProvider != null) {
            hookProvider.orderedStream().forEach(provider -> {
                List<InvocationHook> supplied = provider.hooks();
                if (supplied != null) {
                    all.addAll(supplied);
                }
            });
        }
        all.sort(Comparator.comparingInt(InvocationHook::order));
        this.hooks = List.copyOf(all);
        this.props = props.getPipeline();
        log.info("统一执行管线已装配 hooks={}", this.hooks.stream().map(InvocationHook::name).toList());
    }

    public InvocationResult invoke(InvocationRequest request, InvocationExecutor executor) {
        InvocationContext context = new InvocationContext(request);
        List<InvocationHook> executed = new ArrayList<>();
        try {
            for (InvocationHook hook : hooks) {
                executed.add(hook);
                hook.before(context);
                if (context.isBlocked() && props.isStrictOrder()) {
                    log.info("执行管线被 Hook 阻断 hook={} reason={}", hook.name(), context.getBlockReason());
                    break;
                }
            }
            if (!context.isBlocked()) {
                context.stage("LLM");
                Object value = executor.execute(context);
                context.stage("TOOL");
                context.setValue(value);
                if (context.getDecision().equals("PENDING")) {
                    context.setDecision("COMPLETED");
                }
            }
            context.finish();
            runAfter(executed, context);
        } catch (Throwable error) {
            context.setError(error);
            context.finish();
            runOnError(executed, context, error);
            if (error instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new GovernanceException("智能体执行失败 traceId=" + context.getTraceId(), error);
        }
        return new InvocationResult(
                context.getValue(),
                context.isBlocked(),
                context.getBlockReason(),
                context.getDecision(),
                context.getError(),
                context.latencyMs(),
                context.getTraceId(),
                context.getSpanId(),
                Map.copyOf(context.getStageTimingsMs()),
                Map.copyOf(context.getAttributeMap()));
    }

    private void runAfter(List<InvocationHook> executed, InvocationContext context) {
        // 终态 Hook（skipWhenBlocked=false）即使 before 阶段被阻断也必须执行，
        // 否则阻断链路没有指标和审计闭合。
        for (int i = hooks.size() - 1; i >= 0; i--) {
            InvocationHook hook = hooks.get(i);
            if (context.isBlocked() && hook.skipWhenBlocked()) {
                continue;
            }
            try {
                hook.after(context);
            } catch (Exception e) {
                log.warn("Hook after 执行失败 hook={}", hook.name(), e);
            }
        }
    }

    private void runOnError(List<InvocationHook> executed, InvocationContext context, Throwable error) {
        for (int i = hooks.size() - 1; i >= 0; i--) {
            InvocationHook hook = hooks.get(i);
            if (context.isBlocked() && hook.skipWhenBlocked()) {
                continue;
            }
            try {
                hook.onError(context, error);
            } catch (Exception e) {
                log.warn("Hook onError 执行失败 hook={}", hook.name(), e);
            }
        }
    }

    public List<String> hookNames() {
        return hooks.stream().map(InvocationHook::name).toList();
    }
}
