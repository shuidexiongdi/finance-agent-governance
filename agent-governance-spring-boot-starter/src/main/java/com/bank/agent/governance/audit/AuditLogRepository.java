package com.bank.agent.governance.audit;

import com.bank.agent.governance.config.GovernanceProperties;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.util.regex.Pattern;

/** 审计落库。表名来自配置，做白名单校验防止 SQL 注入。 */
public class AuditLogRepository {

    private static final Pattern SAFE_TABLE = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,63}");

    private final JdbcTemplate jdbc;
    private final String table;

    public AuditLogRepository(JdbcTemplate jdbc, GovernanceProperties props) {
        this.jdbc = jdbc;
        String configured = props.getAudit().getTableName();
        if (!SAFE_TABLE.matcher(configured).matches()) {
            throw new IllegalArgumentException("非法审计表名: " + configured);
        }
        this.table = configured;
    }

    public void insert(AuditEvent e) {
        String sql = "INSERT INTO " + table + " (" +
                "trace_id, tenant_id, user_id, channel, session_id, scenario, action, " +
                "intent_id, decision_path, skill_id, tool_name, args_digest, result_digest, " +
                "risk, latency_ms, tokens, model, decision, created_at) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        jdbc.update(sql,
                e.getTraceId(), e.getTenantId(), e.getUserId(), e.getChannel(), e.getSessionId(),
                e.getScenario(), e.getAction(), e.getIntentId(), e.getDecisionPath(),
                e.getSkillId(), e.getToolName(), e.getArgsDigest(), e.getResultDigest(),
                e.getRisk() == null ? null : e.getRisk().name(),
                e.getLatencyMs(), e.getTokens(), e.getModel(), e.getDecision(),
                Timestamp.from(e.getCreatedAt()));
    }
}
