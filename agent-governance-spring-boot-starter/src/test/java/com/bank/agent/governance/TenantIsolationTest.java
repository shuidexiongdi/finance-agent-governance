package com.bank.agent.governance;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.tenant.TenantSchemaResolver;
import com.bank.agent.governance.tenant.TenantScopedStringRedisTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import static org.mockito.Mockito.mock;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 阶段三租户隔离纯逻辑测试：schema 映射、白名单、fail-closed。
 * 不依赖真实 PG/Redis，便于 CI 快速回归。
 */
class TenantIsolationTest {

    @AfterEach
    void clear() {
        AgentContextHolder.clear();
    }

    private GovernanceProperties.Tenant props() {
        var p = new GovernanceProperties.Tenant();
        p.setEnabled(true);
        p.setSchemaPrefix("t_");
        p.setDefaultSchema("public");
        p.setRedisKeyPrefix("tenant:");
        p.setFailClosed(true);
        p.setTenants(List.of("bank-a", "bank-b"));
        return p;
    }

    @Test
    void tenantMapsToIsolatedSchema() {
        TenantSchemaResolver resolver = new TenantSchemaResolver(props());
        assertEquals("t_bank_a", resolver.schemaOf("bank-a"));
        assertEquals("t_bank_b", resolver.schemaOf("bank-b"));
        assertNotEquals(resolver.schemaOf("bank-a"), resolver.schemaOf("bank-b"));
    }

    @Test
    void hyphenNormalizedToUnderscore() {
        TenantSchemaResolver resolver = new TenantSchemaResolver(props());
        assertEquals("t_bank_a", resolver.schemaOf("BANK-A"));
    }

    @Test
    void unknownTenantRejected() {
        TenantSchemaResolver resolver = new TenantSchemaResolver(props());
        assertThrows(TenantSchemaResolver.AccessDeniedTenantException.class,
                () -> resolver.schemaOf("bank-c"));
    }

    @Test
    void injectionInTenantIdRejected() {
        TenantSchemaResolver resolver = new TenantSchemaResolver(props());
        assertThrows(IllegalArgumentException.class,
                () -> resolver.schemaOf("bank';DROP SCHEMA--"));
    }

    @Test
    void missingContextFailsClosed() {
        TenantSchemaResolver resolver = new TenantSchemaResolver(props());
        assertThrows(IllegalStateException.class, resolver::currentSchema);
    }

    @Test
    void currentSchemaFromContext() {
        AgentContextHolder.set(new AgentContext("bank-b", "u1", "web", "s1",
                List.of("QC"), "contract_callback_qc", "trace-1"));
        TenantSchemaResolver resolver = new TenantSchemaResolver(props());
        assertEquals("t_bank_b", resolver.currentSchema());
    }

    @Test
    void failOpenUsesDefaultSchema() {
        var p = props();
        p.setFailClosed(false);
        TenantSchemaResolver resolver = new TenantSchemaResolver(p);
        assertEquals("public", resolver.currentSchema());
    }

    @Test
    void redisKeyScopedByTenant() {
        var p = props();
        TenantScopedStringRedisTemplate template =
                new TenantScopedStringRedisTemplate(mock(RedisConnectionFactory.class), p);

        AgentContextHolder.set(new AgentContext("bank-a", "u1", "web", "s1",
                List.of("QC"), "contract_callback_qc", "trace-1"));
        assertEquals("tenant:bank-a:agent:hitl:req:123",
                template.scope("agent:hitl:req:123"));

        AgentContextHolder.set(new AgentContext("bank-b", "u1", "web", "s1",
                List.of("QC"), "contract_callback_qc", "trace-2"));
        assertEquals("tenant:bank-b:agent:hitl:req:123",
                template.scope("agent:hitl:req:123"));
        assertNotEquals(
                template.scope("agent:hitl:req:123"),
                "tenant:bank-a:agent:hitl:req:123");
    }

    @Test
    void redisMissingContextFailsClosed() {
        var p = props();
        TenantScopedStringRedisTemplate template =
                new TenantScopedStringRedisTemplate(mock(RedisConnectionFactory.class), p);
        assertThrows(IllegalStateException.class, () -> template.scope("agent:hitl:req:1"));
    }
}
