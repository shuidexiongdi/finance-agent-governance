package com.bank.agent.governance.acl;

import com.bank.agent.governance.common.AclMode;

import java.util.List;

/** 权限数据访问：可替换为行内 IAM 实现。 */
public interface PermissionRepository {

    AclMode agentMode(String tenantId, String agentId);

    AclMode skillMode(String tenantId, String agentId, String skillId);

    List<String> roles(String tenantId, String userId);

    /** 配置版本变化时清空本地缓存。 */
    void reload();
}
