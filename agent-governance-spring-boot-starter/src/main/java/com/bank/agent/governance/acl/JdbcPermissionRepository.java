package com.bank.agent.governance.acl;

import com.bank.agent.governance.common.AclMode;
import com.bank.agent.governance.config.ConfigVersionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 acl_* 表的权限仓储，带本地缓存；配置版本变化时自动失效。
 */
public class JdbcPermissionRepository implements PermissionRepository {

    private static final Logger log = LoggerFactory.getLogger(JdbcPermissionRepository.class);

    private final JdbcTemplate jdbc;
    private final ConfigVersionRegistry registry;
    private final ConcurrentHashMap<String, AclMode> modeCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<String>> rolesCache = new ConcurrentHashMap<>();
    private volatile long loadedVersion = -1L;

    public JdbcPermissionRepository(JdbcTemplate jdbc, ConfigVersionRegistry registry) {
        this.jdbc = jdbc;
        this.registry = registry;
    }

    @Override
    public AclMode agentMode(String tenantId, String agentId) {
        checkVersion();
        return modeCache.computeIfAbsent("A|" + tenantId + "|" + agentId,
                k -> queryMode(
                        "SELECT mode FROM acl_agent_policy WHERE tenant_id=? AND agent_id=?",
                        tenantId, agentId));
    }

    @Override
    public AclMode skillMode(String tenantId, String agentId, String skillId) {
        checkVersion();
        return modeCache.computeIfAbsent("S|" + tenantId + "|" + agentId + "|" + skillId,
                k -> queryMode(
                        "SELECT mode FROM acl_skill_policy WHERE tenant_id=? AND agent_id=? AND skill_id=?",
                        tenantId, agentId, skillId));
    }

    @Override
    public List<String> roles(String tenantId, String userId) {
        checkVersion();
        return rolesCache.computeIfAbsent(tenantId + "|" + userId,
                k -> jdbc.queryForList(
                        "SELECT role FROM acl_user_role WHERE tenant_id=? AND user_id=?",
                        String.class, tenantId, userId));
    }

    @Override
    public void reload() {
        modeCache.clear();
        rolesCache.clear();
        loadedVersion = registry.current().version();
        log.info("权限缓存已重新加载 version={}", loadedVersion);
    }

    private AclMode queryMode(String sql, Object... args) {
        List<String> modes = jdbc.queryForList(sql, String.class, args);
        if (modes.isEmpty()) {
            return AclMode.NONE;
        }
        try {
            return AclMode.valueOf(modes.get(0).toUpperCase());
        } catch (IllegalArgumentException e) {
            log.error("非法 ACL mode: {}", modes.get(0));
            return AclMode.REJECT; // 配置错误时 fail-closed
        }
    }

    private void checkVersion() {
        long version = registry.current().version();
        if (loadedVersion != version) {
            synchronized (this) {
                if (loadedVersion != version) {
                    reload();
                }
            }
        }
    }
}
