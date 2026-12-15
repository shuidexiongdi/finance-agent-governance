package com.bank.agent.governance.rbac;

import com.bank.agent.governance.audit.AuditEvent;
import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.common.AccessDeniedException;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * 阶段四-4：管理面统一鉴权入口。
 * 从 AgentContextHolder 取网关校验后的身份（禁止请求体自报角色），按 RBAC 矩阵校验权限。
 * 拒绝时落审计日志，便于追责。
 */
public class RbacGuard {

    private static final Logger log = LoggerFactory.getLogger(RbacGuard.class);

    private final RbacRolePolicy policy;
    private final AuditLogger auditLogger;

    public RbacGuard(RbacRolePolicy policy, AuditLogger auditLogger) {
        this.policy = policy;
        this.auditLogger = auditLogger;
    }

    /** 校验当前身份是否具备权限，否则抛 AccessDeniedException。 */
    public void require(RbacPermission permission) {
        AgentContext ctx = AgentContextHolder.get();
        List<String> roles = ctx == null ? List.of() : ctx.roles();
        if (policy.allows(roles, permission)) {
            return;
        }
        String user = ctx == null ? "anonymous" : ctx.userId();
        log.warn("管理面鉴权拒绝 user={} roles={} permission={}", user, roles, permission);
        if (auditLogger != null) {
            auditLogger.record(AuditEvent.of("rbac_denied")
                    .userId(user)
                    .tenantId(ctx == null ? null : ctx.tenantId())
                    .sessionId(ctx == null ? null : ctx.sessionId())
                    .scenario(ctx == null ? null : ctx.scenario())
                    .traceId(ctx == null ? null : ctx.traceId())
                    .decision("DENIED")
                    .decisionPath("rbac permission=" + permission.name() + " roles=" + roles));
        }
        throw new AccessDeniedException("权限不足：需要 " + permission.label()
                + "（" + permission.name() + "），当前角色 " + roles);
    }

    public boolean allows(RbacPermission permission) {
        AgentContext ctx = AgentContextHolder.get();
        return policy.allows(ctx == null ? List.of() : ctx.roles(), permission);
    }

    public RbacRolePolicy policy() {
        return policy;
    }
}
