package com.bank.agent.governance.tenant;

import com.bank.agent.governance.config.GovernanceProperties;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 租户 → 物理 schema 名映射。
 * 只接受白名单租户，且对 schema 名做强校验，杜绝 SQL 注入 / 越权路由。
 */
public class TenantSchemaResolver {

    private static final Pattern SAFE_TENANT = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final GovernanceProperties.Tenant props;

    public TenantSchemaResolver(GovernanceProperties.Tenant props) {
        this.props = props;
    }

    /** 从当前 ThreadLocal 上下文解析 schema；无上下文时按 failClosed 策略处理。 */
    public String currentSchema() {
        var ctx = com.bank.agent.governance.context.AgentContextHolder.get();
        if (ctx == null || ctx.tenantId() == null || ctx.tenantId().isBlank()) {
            if (props.isFailClosed()) {
                throw new IllegalStateException("租户上下文缺失，拒绝访问数据源（fail-closed）");
            }
            return props.getDefaultSchema();
        }
        return schemaOf(ctx.tenantId());
    }

    /** tenantId → schema 名，带白名单与字符校验。 */
    public String schemaOf(String tenantId) {
        if (tenantId == null || !SAFE_TENANT.matcher(tenantId).matches()) {
            throw new IllegalArgumentException("非法 tenantId: " + tenantId);
        }
        // 白名单校验大小写不敏感，与实际 schema 归一化保持一致
        boolean allowed = props.getTenants().isEmpty() || props.getTenants().stream()
                .anyMatch(t -> t.equalsIgnoreCase(tenantId));
        if (!allowed) {
            throw new AccessDeniedTenantException("租户不在白名单: " + tenantId);
        }
        String normalized = tenantId.toLowerCase(Locale.ROOT).replace('-', '_');
        return props.getSchemaPrefix() + normalized;
    }

    /** 供路由 key 使用：无上下文返回默认 schema 名，不抛异常。 */
    public String routeKeyOr(String fallback) {
        try {
            return currentSchema();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** 白名单拒绝异常，便于上层映射为 403。 */
    public static class AccessDeniedTenantException extends RuntimeException {
        public AccessDeniedTenantException(String message) {
            super(message);
        }
    }
}
