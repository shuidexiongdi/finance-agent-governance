package com.bank.agent.governance.runtime.hook;

import com.bank.agent.governance.audit.AuditEvent;
import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.runtime.InvocationContext;
import com.bank.agent.governance.runtime.InvocationHook;
import com.bank.agent.governance.runtime.InvocationStage;

/** 统一执行审计 Hook：闭合前置层 traceId，记录终态与摘要。 */
public class AuditHook implements InvocationHook {

    private final AuditLogger auditLogger;

    public AuditHook(AuditLogger auditLogger) {
        this.auditLogger = auditLogger;
    }

    @Override
    public String name() {
        return "audit";
    }

    @Override
    public int order() {
        return InvocationStage.AUDIT.order();
    }

    @Override
    public boolean skipWhenBlocked() {
        return false;
    }

    @Override
    public void after(InvocationContext context) {
        String resultDigest = context.getAttribute("result.digest", String.class);
        auditLogger.record(AuditEvent.of("agent_invocation_completed")
                .scenario(context.getScenario())
                .intentId(context.getIntentId())
                .skillId(context.getSkillId())
                .toolName(context.getToolName())
                .resultDigest(resultDigest)
                .risk(context.getRisk())
                .latencyMs(context.latencyMs())
                .tokens((int) context.getTokens())
                .model(context.getModel())
                .decision(context.getDecision()));
    }

    @Override
    public void onError(InvocationContext context, Throwable error) {
        auditLogger.record(AuditEvent.of("agent_invocation_failed")
                .scenario(context.getScenario())
                .intentId(context.getIntentId())
                .skillId(context.getSkillId())
                .toolName(context.getToolName())
                .risk(context.getRisk())
                .latencyMs(context.latencyMs())
                .decision("ERROR")
                .decisionPath(error.getClass().getSimpleName() + ": " + error.getMessage()));
    }
}
