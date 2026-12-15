package com.bank.agent.governance.skill;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 技能版本产物的关系库实现。表由 governance schema 提供（默认 agent_skill_version）。
 * 方言自适应：PostgreSQL 走 ON CONFLICT，H2 走 MERGE，其它走 UPDATE-then-INSERT。
 */
public class JdbcSkillArtifactStore implements SkillArtifactStore {

    private static final Logger log = LoggerFactory.getLogger(JdbcSkillArtifactStore.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final String table;
    private volatile String dialect;

    public JdbcSkillArtifactStore(JdbcTemplate jdbc, ObjectMapper objectMapper, String table) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        if (table == null || !table.matches("[A-Za-z][A-Za-z0-9_]{0,63}")) {
            throw new IllegalArgumentException("非法表名: " + table);
        }
        this.table = table;
    }

    private String dialect() {
        if (dialect == null) {
            synchronized (this) {
                if (dialect == null) {
                    String product = "unknown";
                    try {
                        product = jdbc.execute((ConnectionCallback<String>) c ->
                                c.getMetaData().getDatabaseProductName());
                    } catch (RuntimeException e) {
                        log.warn("探测数据库方言失败，使用通用 upsert: {}", e.getMessage());
                    }
                    String p = product == null ? "" : product.toLowerCase();
                    dialect = p.contains("postgres") ? "postgres" : p.contains("h2") ? "h2" : "generic";
                }
            }
        }
        return dialect;
    }

    @Override
    public void save(SkillVersion v) {
        Object[] args = {
                v.skillId(), v.version(), json(v.spec()), v.status().name(),
                String.join(",", v.grayTenants()), v.gateReportId(), v.gatePassed(),
                v.publishedBy(), Timestamp.from(v.createdAt())
        };
        switch (dialect()) {
            case "postgres" -> jdbc.update(
                    "INSERT INTO " + table + " (skill_id, version, spec_json, status, gray_tenants, " +
                            "gate_report_id, gate_passed, published_by, created_at) VALUES (?,?,?,?,?,?,?,?,?) " +
                            "ON CONFLICT (skill_id, version) DO UPDATE SET spec_json=EXCLUDED.spec_json, " +
                            "status=EXCLUDED.status, gray_tenants=EXCLUDED.gray_tenants, " +
                            "gate_report_id=EXCLUDED.gate_report_id, gate_passed=EXCLUDED.gate_passed, " +
                            "published_by=EXCLUDED.published_by, created_at=EXCLUDED.created_at", args);
            case "h2" -> jdbc.update(
                    "MERGE INTO " + table + " (skill_id, version, spec_json, status, gray_tenants, " +
                            "gate_report_id, gate_passed, published_by, created_at) KEY (skill_id, version) " +
                            "VALUES (?,?,?,?,?,?,?,?,?)", args);
            default -> {
                int updated = jdbc.update(
                        "UPDATE " + table + " SET spec_json=?, status=?, gray_tenants=?, gate_report_id=?, " +
                                "gate_passed=?, published_by=?, created_at=? WHERE skill_id=? AND version=?",
                        json(v.spec()), v.status().name(), String.join(",", v.grayTenants()),
                        v.gateReportId(), v.gatePassed(), v.publishedBy(), Timestamp.from(v.createdAt()),
                        v.skillId(), v.version());
                if (updated == 0) {
                    jdbc.update("INSERT INTO " + table + " (skill_id, version, spec_json, status, gray_tenants, " +
                                    "gate_report_id, gate_passed, published_by, created_at) VALUES (?,?,?,?,?,?,?,?,?)",
                            args);
                }
            }
        }
    }

    @Override
    public void updateStatus(String skillId, String version, SkillVersion.Status status) {
        jdbc.update("UPDATE " + table + " SET status=? WHERE skill_id=? AND version=?",
                status.name(), skillId, version);
    }

    @Override
    public Optional<SkillVersion> find(String skillId, String version) {
        List<SkillVersion> rows = jdbc.query(
                "SELECT skill_id, version, spec_json, status, gray_tenants, gate_report_id, gate_passed, " +
                        "published_by, created_at FROM " + table + " WHERE skill_id=? AND version=?",
                (rs, i) -> map(rs), skillId, version);
        return rows.stream().findFirst();
    }

    @Override
    public List<SkillVersion> list(String skillId) {
        List<SkillVersion> rows = jdbc.query(
                "SELECT skill_id, version, spec_json, status, gray_tenants, gate_report_id, gate_passed, " +
                        "published_by, created_at FROM " + table + " WHERE skill_id=?",
                (rs, i) -> map(rs), skillId);
        rows.sort(Comparator.comparing(SkillVersion::createdAt).reversed());
        return rows;
    }

    @Override
    public List<SkillVersion> listAll() {
        List<SkillVersion> rows = jdbc.query(
                "SELECT skill_id, version, spec_json, status, gray_tenants, gate_report_id, gate_passed, " +
                        "published_by, created_at FROM " + table, (rs, i) -> map(rs));
        rows.sort(Comparator.comparing(SkillVersion::createdAt).reversed());
        return rows;
    }

    private SkillVersion map(java.sql.ResultSet rs) throws java.sql.SQLException {
        String gray = rs.getString("gray_tenants");
        List<String> tenants = gray == null || gray.isBlank()
                ? List.of() : List.of(gray.split(","));
        Instant created = rs.getTimestamp("created_at").toInstant();
        return new SkillVersion(
                rs.getString("skill_id"), rs.getString("version"),
                fromJson(rs.getString("spec_json"), SkillRuleSpec.class),
                SkillVersion.Status.valueOf(rs.getString("status")),
                tenants, rs.getString("gate_report_id"),
                rs.getBoolean("gate_passed"), rs.getString("published_by"), created);
    }

    private String json(Object v) {
        try {
            return objectMapper.writeValueAsString(v);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("技能内容序列化失败", e);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("技能内容反序列化失败", e);
        }
    }
}
