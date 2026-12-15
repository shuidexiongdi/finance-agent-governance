package com.bank.agent.governance.acl;

import com.bank.agent.governance.common.AclMode;
import com.bank.agent.governance.common.AccessDeniedException;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.observability.LayerType;
import com.bank.agent.governance.observability.MetricsRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * User-Agent-Skill 三级权限守卫。
 * - FILTER：从 Agent 可见技能列表移除（模型根本看不到）；
 * - REJECT：可见但执行时拒绝，并记录越权拦截。
 *
 * 注意：这只是第一道闸。工具内部必须再做行内业务权限校验，不能只靠提示词。
 *
 * <p>在真实工具放行点 assertExecutable 埋 tool 层指标：call.count/duration、
 * decision.count（allowed/denied）、拒绝时 blocked.count（acl_denied）。
 * 未发生的工具调用不记，保证指标与真实调用一致。</p>
 */
public class SkillPermissionGuard {

    private static final Logger log = LoggerFactory.getLogger(SkillPermissionGuard.class);

    private final PermissionRepository repository;
    private final MetricsRegistry metrics;

    public SkillPermissionGuard(PermissionRepository repository) {
        this(repository, null);
    }

    public SkillPermissionGuard(PermissionRepository repository, MetricsRegistry metrics) {
        this.repository = repository;
        this.metrics = metrics;
    }

    /** 返回对当前用户可见的技能列表。 */
    public List<String> visibleSkills(String agentId, Collection<String> candidates) {
        AgentContext ctx = AgentContextHolder.require();
        List<String> visible = new ArrayList<>();
        for (String skill : candidates) {
            AclMode agentMode = repository.agentMode(ctx.tenantId(), agentId);
            if (agentMode == AclMode.REJECT) {
                log.warn("Agent 级拒绝 tenant={} agent={}", ctx.tenantId(), agentId);
                continue;
            }
            AclMode mode = repository.skillMode(ctx.tenantId(), agentId, skill);
            if (mode != AclMode.FILTER) {
                visible.add(skill);
            }
        }
        return visible;
    }

    /** 执行前二次校验。越权时记 tool 层拒绝指标后抛异常。 */
    public void assertExecutable(String agentId, String skillId) {
        long start = System.nanoTime();
        AgentContext ctx = AgentContextHolder.require();
        AclMode agentMode = repository.agentMode(ctx.tenantId(), agentId);
        AclMode skillMode = repository.skillMode(ctx.tenantId(), agentId, skillId);
        if (agentMode == AclMode.REJECT || skillMode == AclMode.REJECT
                || skillMode == AclMode.FILTER) {
            String msg = "越权拦截 tenant=" + ctx.tenantId() + " user=" + ctx.userId()
                    + " agent=" + agentId + " skill=" + skillId
                    + " agentMode=" + agentMode + " skillMode=" + skillMode;
            log.warn(msg);
            toolMetrics(ctx.scenario(), start, "denied", false, "acl_denied");
            throw new AccessDeniedException(msg);
        }
        toolMetrics(ctx.scenario(), start, "allowed", true, null);
    }

    private void toolMetrics(String scenario, long start, String decision,
                             boolean success, String reason) {
        if (metrics == null) {
            return;
        }
        long latencyMs = (System.nanoTime() - start) / 1_000_000;
        metrics.record(LayerType.TOOL, "call", scenario, latencyMs, success, null);
        metrics.recordDecision(LayerType.TOOL, decision, scenario, success);
        if (reason != null) {
            metrics.recordBlocked(LayerType.TOOL, reason, scenario);
        }
    }

    public boolean hasRole(String role) {
        AgentContext ctx = AgentContextHolder.require();
        return ctx.hasRole(role)
                || repository.roles(ctx.tenantId(), ctx.userId()).contains(role);
    }
}
