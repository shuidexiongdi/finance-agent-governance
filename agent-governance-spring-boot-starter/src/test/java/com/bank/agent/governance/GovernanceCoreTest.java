package com.bank.agent.governance;

import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.workspace.WorkspaceResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** 纯逻辑单测，不依赖 Redis/数据库，便于 CI 快速跑。 */
class GovernanceCoreTest {

    @AfterEach
    void clear() {
        AgentContextHolder.clear();
    }

    @Test
    void threadKeyIsStableAndTenantScoped() {
        AgentContext a = new AgentContext("t1", "u1", "web", "s1", java.util.List.of(), null);
        AgentContext b = new AgentContext("t1", "u1", "web", "s1", java.util.List.of(), null);
        AgentContext c = new AgentContext("t2", "u1", "web", "s1", java.util.List.of(), null);
        assertEquals(a.threadKey(), b.threadKey());
        assertNotEquals(a.threadKey(), c.threadKey());
        assertTrue(a.threadKey().length() < 255, "PostgresSaver thread_id 必须 <255 字符");
    }

    @Test
    void workspaceResolverIsolatesTenantAndScenario() {
        GovernanceProperties.Workspace props = new GovernanceProperties.Workspace();
        props.setRoot("/tmp/agent-gov-test");
        WorkspaceResolver resolver = new WorkspaceResolver(props);
        AgentContextHolder.set(new AgentContext("tenantA", "u1", "web", "s1", java.util.List.of(), null));

        Path path = resolver.resolve("wealth_summary");
        assertEquals(Path.of("/tmp/agent-gov-test/tenantA/wealth_summary"), path);
        assertArrayEquals(new String[]{"tenantA", "u1", "wealth_summary", "memories"},
                resolver.memoryNamespace("wealth_summary"));
    }

    @Test
    void workspaceResolverRejectsPathTraversal() {
        GovernanceProperties.Workspace props = new GovernanceProperties.Workspace();
        props.setRoot("/tmp/agent-gov-test");
        WorkspaceResolver resolver = new WorkspaceResolver(props);
        AgentContextHolder.set(new AgentContext("tenantA", "u1", "web", "s1", java.util.List.of(), null));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve("../../etc"));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve("tenantA", "bad/name"));
    }

    @Test
    void auditDigestNeverContainsPlaintext() {
        String digest = AuditLogger.digest("6222021234567890123");
        assertTrue(digest.startsWith("sha256:"));
        assertFalse(digest.contains("6222"));
        assertEquals(digest, AuditLogger.digest("6222021234567890123"));
    }
}
