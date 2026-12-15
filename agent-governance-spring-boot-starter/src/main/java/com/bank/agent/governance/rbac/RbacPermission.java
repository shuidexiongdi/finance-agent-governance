package com.bank.agent.governance.rbac;

/**
 * 阶段四-4：管理面权限点。
 * 每个管理接口声明所需权限，由 RbacGuard 统一校验，避免各处散落角色判断。
 */
public enum RbacPermission {
    /** 查看审计日志（只读）。 */
    AUDIT_READ("审计查询"),
    /** 查看评测报告与门禁。 */
    EVAL_READ("评测查看"),
    /** 触发评测跑批。 */
    EVAL_RUN("评测跑批"),
    /** 发布/回滚治理配置。 */
    CONFIG_WRITE("配置发布"),
    /** 发布/灰度/回滚技能版本。 */
    SKILL_PUBLISH("技能发布"),
    /** 审批高风险结论（合规官专属）。 */
    APPROVAL_DECIDE("风险审批"),
    /** 查看用户角色与权限矩阵。 */
    RBAC_READ("权限查看"),
    /** 管理用户角色。 */
    RBAC_WRITE("权限管理");

    private final String label;

    RbacPermission(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
