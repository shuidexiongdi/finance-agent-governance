package com.bank.agent.governance;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.rbac.RbacPermission;
import com.bank.agent.governance.rbac.RbacRolePolicy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段四-4：RBAC 权限矩阵与职责分离单元测试。 */
class RbacRolePolicyTest {

    private final RbacRolePolicy policy = new RbacRolePolicy(new GovernanceProperties.Rbac());

    @Test
    void adminCanWriteConfigButCannotApprove() {
        assertTrue(policy.allows(List.of("ADMIN"), RbacPermission.CONFIG_WRITE));
        assertTrue(policy.allows(List.of("ADMIN"), RbacPermission.SKILL_PUBLISH));
        assertFalse(policy.allows(List.of("ADMIN"), RbacPermission.APPROVAL_DECIDE),
                "职责分离：管理员不得有审批权");
        assertFalse(policy.allows(List.of("ADMIN"), RbacPermission.AUDIT_READ),
                "管理员不应有审计读权限");
    }

    @Test
    void complianceCanApproveButCannotWriteConfig() {
        assertTrue(policy.allows(List.of("COMPLIANCE"), RbacPermission.APPROVAL_DECIDE));
        assertTrue(policy.allows(List.of("COMPLIANCE"), RbacPermission.AUDIT_READ));
        assertFalse(policy.allows(List.of("COMPLIANCE"), RbacPermission.CONFIG_WRITE),
                "职责分离：合规官不得改配置");
        assertFalse(policy.allows(List.of("COMPLIANCE"), RbacPermission.SKILL_PUBLISH));
    }

    @Test
    void auditorIsReadOnly() {
        assertTrue(policy.allows(List.of("AUDITOR"), RbacPermission.AUDIT_READ));
        assertFalse(policy.allows(List.of("AUDITOR"), RbacPermission.APPROVAL_DECIDE));
        assertFalse(policy.allows(List.of("AUDITOR"), RbacPermission.CONFIG_WRITE));
    }

    @Test
    void anyRoleInListCanGrantPermission() {
        assertTrue(policy.allows(List.of("QC", "COMPLIANCE"), RbacPermission.APPROVAL_DECIDE));
        assertFalse(policy.allows(List.of("QC"), RbacPermission.APPROVAL_DECIDE));
    }

    @Test
    void configOverrideReplacesBuiltinRole() {
        GovernanceProperties.Rbac props = new GovernanceProperties.Rbac();
        props.getRoles().put("ADMIN", List.of("APPROVAL_DECIDE"));
        RbacRolePolicy custom = new RbacRolePolicy(props);
        assertTrue(custom.allows(List.of("ADMIN"), RbacPermission.APPROVAL_DECIDE));
        assertFalse(custom.allows(List.of("ADMIN"), RbacPermission.CONFIG_WRITE),
                "配置覆盖后应替换内置矩阵");
    }

    @Test
    void matrixContainsAllBuiltinRoles() {
        var matrix = policy.matrix();
        assertTrue(matrix.containsKey("ADMIN"));
        assertTrue(matrix.containsKey("COMPLIANCE"));
        assertTrue(matrix.containsKey("AUDITOR"));
        assertTrue(matrix.containsKey("QC"));
    }
}
