package com.bank.agent.governance.eval;

import com.bank.agent.governance.config.GovernanceProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.util.regex.Pattern;

import static com.bank.agent.governance.eval.EvalMask.mask;

/** 默认实现：独立 logger + 评测表，便于离线跑门禁报表。 */
public class DefaultEvalHook implements EvalHook {

    private static final Pattern SAFE_TABLE = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,63}");

    private final Logger logger;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final String table;

    public DefaultEvalHook(GovernanceProperties props, JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.logger = LoggerFactory.getLogger(props.getEval().getLoggerName());
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        String configured = props.getEval().getTableName();
        if (!SAFE_TABLE.matcher(configured).matches()) {
            throw new IllegalArgumentException("非法评测表名: " + configured);
        }
        this.table = configured;
    }

    @Override
    public void record(EvalSample sample) {
        try {
            logger.info(objectMapper.writeValueAsString(sample));
        } catch (JsonProcessingException e) {
            logger.warn("评测样本序列化失败", e);
        }
        String sql = "INSERT INTO " + table + " (" +
                "scenario, tenant_id, query, intent_id, expected_skill, actual_skill, " +
                "success, compliance_reject, risk, latency_ms, cost, created_at) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?)";
        jdbc.update(sql,
                sample.scenario(), sample.tenantId(), mask(sample.query()), sample.intentId(),
                sample.expectedSkill(), sample.actualSkill(), sample.success(),
                sample.complianceReject(),
                sample.risk() == null ? null : sample.risk().name(),
                sample.latencyMs(), sample.cost(), Timestamp.from(sample.createdAt()));
    }
}
