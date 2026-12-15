package com.bank.agent.governance;

import com.bank.agent.governance.acl.SkillPermissionGuard;
import com.bank.agent.governance.audit.AuditEvent;
import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.common.RiskLevel;
import com.bank.agent.governance.config.ConfigVersionRegistry;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.eval.EvalHook;
import com.bank.agent.governance.eval.EvalSample;
import com.bank.agent.governance.intent.IntentRoute;
import com.bank.agent.governance.intent.IntentRouter;
import com.bank.agent.governance.workspace.WorkspaceResolver;

import java.util.Collection;
import java.util.List;

/**
 * 治理层统一门面。场景应用只需在 Agent 调用前后各调一次：
 * <pre>
 * PreflightResult r = governance.preflight(agentId, scenarioId, userQuery, allSkills);
 * ... 执行 agent.call ...
 * governance.eval(EvalSample.of(scenarioId, userQuery, r.visibleSkills().get(0), true, cost));
 * </pre>
 */
public class GovernanceService {

    private final IntentRouter intentRouter;
    private final SkillPermissionGuard permissionGuard;
    private final WorkspaceResolver workspaceResolver;
    private final AuditLogger auditLogger;
    private final EvalHook evalHook;
    private final ConfigVersionRegistry configRegistry;

    public GovernanceService(IntentRouter intentRouter,
                             SkillPermissionGuard permissionGuard,
                             WorkspaceResolver workspaceResolver,
                             AuditLogger auditLogger,
                             EvalHook evalHook,
                             ConfigVersionRegistry configRegistry) {
        this.intentRouter = intentRouter;
        this.permissionGuard = permissionGuard;
        this.workspaceResolver = workspaceResolver;
        this.auditLogger = auditLogger;
        this.evalHook = evalHook;
        this.configRegistry = configRegistry;
    }

    /**
     * 调用 Agent 前的统一治理：意图路由 → 权限过滤 → 风险判定 → 工作区隔离 → 审计留痕。
     */
    public PreflightResult preflight(String agentId, String scenarioId, String query,
                                     Collection<String> candidateSkills) {
        long start = System.nanoTime();
        IntentRoute route = intentRouter.route(query);
        Collection<String> skills = candidateSkills;
        if (skills == null || skills.isEmpty()) {
            String declared = route.matched() ? route.intent().getSkill() : null;
            skills = declared == null ? List.of() : List.of(declared);
        }
        List<String> visible = route.matched()
                ? permissionGuard.visibleSkills(agentId, skills)
                : List.of();

        boolean approvalRequired = false;
        RiskLevel risk = RiskLevel.LOW;
        if (route.matched()) {
            risk = route.intent().getRisk();
            approvalRequired = route.intent().isHitl() || risk.atLeast(RiskLevel.HIGH);
        }

        String workspace = workspaceResolver.resolve(scenarioId).toString();
        String decisionPath = route.decisionPath()
                + " -> acl(visible=" + visible.size() + ")"
                + " -> risk(" + risk + ")"
                + (approvalRequired ? " -> HITL" : "");

        auditLogger.record(AuditEvent.of("agent_preflight")
                .scenario(scenarioId)
                .intentId(route.matched() ? route.intent().getId() : "unmatched")
                .skillId(route.matched() ? route.intent().getSkill() : null)
                .decisionPath(decisionPath)
                .risk(risk)
                .latencyMs((System.nanoTime() - start) / 1_000_000)
                .decision(route.matched() ? "ROUTED" : "REJECTED"));

        return new PreflightResult(route, visible, approvalRequired, workspace, decisionPath,
                configRegistry.current().version());
    }

    /** 执行工具前调用，越权直接抛 AccessDeniedException。 */
    public void assertToolAllowed(String agentId, String skillId) {
        assertToolAllowed(agentId, skillId, null, null);
    }

    /** 带场景与参数摘要的工具放行审计，供场景应用补充上下文。 */
    public void assertToolAllowed(String agentId, String skillId, String scenarioId,
                                  String argsDigest) {
        permissionGuard.assertExecutable(agentId, skillId);
        auditLogger.record(AuditEvent.of("tool_call")
                .scenario(scenarioId)
                .skillId(skillId)
                .toolName(skillId)
                .argsDigest(argsDigest)
                .decision("ALLOWED"));
    }

    public void audit(AuditEvent event) {
        auditLogger.record(event);
    }

    public void eval(EvalSample sample) {
        evalHook.record(sample);
    }

    public long configVersion() {
        return configRegistry.current().version();
    }

    public record PreflightResult(
            IntentRoute route,
            List<String> visibleSkills,
            boolean approvalRequired,
            String workspace,
            String decisionPath,
            long configVersion) {

        public boolean allowed() {
            return route.matched() && !visibleSkills.isEmpty();
        }

        public String tenantId() {
            var ctx = AgentContextHolder.get();
            return ctx == null ? null : ctx.tenantId();
        }
    }
}
