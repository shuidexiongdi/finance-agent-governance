package com.bank.agent.governance.rbac;

import com.bank.agent.governance.config.GovernanceProperties;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 阶段四-4：角色 → 权限点映射（RBAC）。
 *
 * <p>职责分离（SoD）内置约束：</p>
 * <ul>
 *   <li>ADMIN（系统管理员）：可发配置/灰度技能/跑评测，但<b>没有</b> APPROVAL_DECIDE 审批权，
 *       也没有审计读权限——"发配置的人不能审批自己触发的高风险结论"；</li>
 *   <li>COMPLIANCE（合规官）：有审批权 + 审计读 + 评测读，但<b>没有</b> CONFIG_WRITE/SKILL_PUBLISH——
 *       "审批的人不能改配置"；</li>
 *   <li>AUDITOR（审计员）：只读审计与评测，无任何写权限。</li>
 * </ul>
 * 权限矩阵可通过 {@code agent.governance.rbac.roles.*} 覆盖，便于对接企业自己的角色体系。
 */
public class RbacRolePolicy {

    private final Map<String, Set<RbacPermission>> roles;

    public RbacRolePolicy(GovernanceProperties.Rbac props) {
        Map<String, Set<RbacPermission>> builtin = new LinkedHashMap<>();
        builtin.put("ADMIN", Collections.unmodifiableSet(EnumSet.of(
                RbacPermission.CONFIG_WRITE,
                RbacPermission.SKILL_PUBLISH,
                RbacPermission.EVAL_RUN,
                RbacPermission.EVAL_READ,
                RbacPermission.RBAC_READ)));
        builtin.put("COMPLIANCE", Collections.unmodifiableSet(EnumSet.of(
                RbacPermission.APPROVAL_DECIDE,
                RbacPermission.AUDIT_READ,
                RbacPermission.EVAL_READ)));
        builtin.put("AUDITOR", Collections.unmodifiableSet(EnumSet.of(
                RbacPermission.AUDIT_READ,
                RbacPermission.EVAL_READ)));
        builtin.put("QC", Collections.unmodifiableSet(EnumSet.noneOf(RbacPermission.class)));

        // 配置覆盖：同名角色用配置值替换，新增角色直接加入
        Map<String, Set<RbacPermission>> merged = new LinkedHashMap<>(builtin);
        props.getRoles().forEach((name, permissions) -> {
            Set<RbacPermission> set = EnumSet.noneOf(RbacPermission.class);
            for (String p : permissions) {
                try {
                    set.add(RbacPermission.valueOf(p.trim().toUpperCase()));
                } catch (IllegalArgumentException ignored) {
                    // 忽略未知权限点，避免一个拼写错误导致整个管理面不可用
                }
            }
            merged.put(name.toUpperCase(), Collections.unmodifiableSet(set));
        });
        this.roles = Collections.unmodifiableMap(merged);
    }

    /** 判断角色集合是否拥有某权限（任一角色拥有即可）。 */
    public boolean allows(List<String> userRoles, RbacPermission permission) {
        if (userRoles == null) {
            return false;
        }
        for (String role : userRoles) {
            Set<RbacPermission> permissions = roles.get(role == null ? "" : role.toUpperCase());
            if (permissions != null && permissions.contains(permission)) {
                return true;
            }
        }
        return false;
    }

    /** 权限矩阵视图，供管理页面展示。 */
    public Map<String, List<String>> matrix() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        roles.forEach((role, permissions) -> {
            List<String> names = new ArrayList<>();
            permissions.forEach(p -> names.add(p.name()));
            Collections.sort(names);
            out.put(role, names);
        });
        return out;
    }

    public Set<String> roleNames() {
        return roles.keySet();
    }
}
