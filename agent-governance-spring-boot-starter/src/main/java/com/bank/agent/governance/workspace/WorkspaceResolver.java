package com.bank.agent.governance.workspace;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;

import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * 工作区路径隔离：tenant + scenario 两级目录，杜绝路径穿越。
 * 生产环境工作区不应作为长期记忆源，仅放人格/技能定义；记忆走 PG + Redis。
 */
public class WorkspaceResolver {

    private final GovernanceProperties.Workspace props;
    private final Pattern idPattern;

    public WorkspaceResolver(GovernanceProperties.Workspace props) {
        this.props = props;
        this.idPattern = Pattern.compile(props.getIdPattern());
    }

    public Path resolve(String scenarioId) {
        AgentContext ctx = AgentContextHolder.require();
        return resolve(ctx.tenantId(), scenarioId);
    }

    public Path resolve(String tenantId, String scenarioId) {
        validate(tenantId, "tenantId");
        validate(scenarioId, "scenarioId");
        Path path = Path.of(props.getRoot()).resolve(tenantId).resolve(scenarioId).normalize();
        if (props.isAutoCreate()) {
            try {
                java.nio.file.Files.createDirectories(path);
            } catch (Exception e) {
                throw new IllegalStateException("创建工作区失败: " + path, e);
            }
        }
        return path;
    }

    /**
     * 长期记忆 namespace：不与 workspace 路径混用，避免文件/数据库双写漂移。
     */
    public String[] memoryNamespace(String scenarioId) {
        AgentContext ctx = AgentContextHolder.require();
        return new String[]{ctx.tenantId(), ctx.userId(), scenarioId, "memories"};
    }

    private void validate(String id, String name) {
        if (id == null || !idPattern.matcher(id).matches()) {
            throw new IllegalArgumentException("非法 " + name + "，仅允许 " + props.getIdPattern() + ": " + id);
        }
    }
}
