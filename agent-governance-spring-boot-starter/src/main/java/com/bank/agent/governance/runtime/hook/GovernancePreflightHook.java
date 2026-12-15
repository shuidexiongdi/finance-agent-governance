package com.bank.agent.governance.runtime.hook;

import com.bank.agent.governance.GovernanceService;
import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.runtime.InvocationContext;
import com.bank.agent.governance.runtime.InvocationHook;
import com.bank.agent.governance.runtime.InvocationStage;

/** 治理前置 Hook：意图路由 + 权限过滤 + 工作区隔离 + 审计启动。 */
public class GovernancePreflightHook implements InvocationHook {

    private final GovernanceService governance;

    public GovernancePreflightHook(GovernanceService governance) {
        this.governance = governance;
    }

    @Override
    public String name() {
        return "governance-preflight";
    }

    @Override
    public int order() {
        return InvocationStage.PREFLIGHT.order();
    }

    @Override
    public void before(InvocationContext context) {
        GovernanceService.PreflightResult preflight = governance.preflight(
                context.getAgentId(), context.getScenario(), context.getQuery(), context.getSkills());
        context.setAttribute("preflight", preflight);
        context.setDecision(preflight.allowed() ? "ROUTED" : "REJECTED");
        if (preflight.route().matched()) {
            context.setIntentId(preflight.route().intent().getId());
            context.setSkillId(preflight.route().intent().getSkill());
            context.setRisk(preflight.route().intent().getRisk());
        }
        context.stage("INTENT");
        if (!preflight.allowed()) {
            context.markBlocked("意图未命中或技能不可见");
            return;
        }
        String skill = context.getSkillId() == null
                ? (context.getSkills().isEmpty() ? null : context.getSkills().get(0))
                : context.getSkillId();
        if (skill != null) {
            governance.assertToolAllowed(context.getAgentId(), skill,
                    context.getScenario(), AuditLogger.digest(context.getQuery()));
            context.setSkillId(skill);
            context.setToolName(skill);
        }
        context.stage("ACL");
    }
}
