package com.bank.agent.governance.eval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 默认评测产物存储：落关系库，表由 governance-schema.sql 提供。
 * 报告 JSON 保留四维度明细，可用 traceId 回放审计链。
 */
public class JdbcEvalArtifactStore implements EvalArtifactStore {

    private static final Logger log = LoggerFactory.getLogger(JdbcEvalArtifactStore.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final String setTable;
    private final String reportTable;
    private final String gateTable;
    private volatile String dialect;

    public JdbcEvalArtifactStore(JdbcTemplate jdbc, ObjectMapper objectMapper,
                                 String setTable, String reportTable, String gateTable) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.setTable = safeTable(setTable);
        this.reportTable = safeTable(reportTable);
        this.gateTable = safeTable(gateTable);
    }

    /**
     * 延迟探测数据库方言（避免构造期强依赖连接）：
     * - PostgreSQL 走 ON CONFLICT；
     * - H2 走 MERGE INTO KEY；
     * - 其他走 UPDATE-then-INSERT 的通用实现。
     */
    private String dialect() {
        if (dialect == null) {
            synchronized (this) {
                if (dialect == null) {
                    String product = "unknown";
                    try {
                        product = jdbc.execute((ConnectionCallback<String>) con ->
                                con.getMetaData().getDatabaseProductName());
                    } catch (RuntimeException e) {
                        log.warn("探测数据库方言失败，使用通用 upsert: {}", e.getMessage());
                    }
                    String p = product == null ? "" : product.toLowerCase();
                    dialect = p.contains("postgres") ? "postgres"
                            : p.contains("h2") ? "h2" : "generic";
                    log.info("评测产物存储方言探测结果 product={} dialect={}", product, dialect);
                }
            }
        }
        return dialect;
    }

    private static String safeTable(String name) {
        if (name == null || !name.matches("[A-Za-z][A-Za-z0-9_]{0,63}")) {
            throw new IllegalArgumentException("非法表名: " + name);
        }
        return name;
    }

    @Override
    public void saveSet(EvalSet set) {
        // 指纹必须由当前用例内容重算，不能信任反序列化带入的旧值，否则覆盖检测会被绕过。
        set.setFingerprint(set.computeFingerprint());
        // 已审批/发布的评测集不可静默覆盖；内容变化必须生成新版本。
        findSet(set.getName(), set.getVersion()).ifPresent(existing -> {
            if (existing.isImmutable() && !existing.getFingerprint().equals(set.getFingerprint())) {
                throw new IllegalArgumentException("评测集已审批，禁止覆盖内容: "
                        + set.getName() + "/" + set.getVersion()
                        + " 请新建版本。旧指纹=" + existing.getFingerprint()
                        + " 新指纹=" + set.getFingerprint());
            }
        });
        Object[] args = {
                set.getName(), set.getVersion(), set.getScenario(), set.getDescription(),
                json(set), Timestamp.from(set.getCreatedAt())
        };
        switch (dialect()) {
            case "postgres" -> jdbc.update(
                    "INSERT INTO " + setTable + " (name, version, scenario, description, payload, created_at) " +
                            "VALUES (?,?,?,?,?,?) ON CONFLICT (name, version) DO UPDATE SET " +
                            "scenario=EXCLUDED.scenario, description=EXCLUDED.description, " +
                            "payload=EXCLUDED.payload, created_at=EXCLUDED.created_at", args);
            case "h2" -> jdbc.update(
                    "MERGE INTO " + setTable + " (name, version, scenario, description, payload, created_at) " +
                            "KEY (name, version) VALUES (?,?,?,?,?,?)", args);
            default -> {
                int updated = jdbc.update(
                        "UPDATE " + setTable + " SET scenario=?, description=?, payload=?, created_at=? " +
                                "WHERE name=? AND version=?",
                        set.getScenario(), set.getDescription(), json(set),
                        Timestamp.from(set.getCreatedAt()), set.getName(), set.getVersion());
                if (updated == 0) {
                    jdbc.update("INSERT INTO " + setTable +
                                    " (name, version, scenario, description, payload, created_at) " +
                                    "VALUES (?,?,?,?,?,?)", args);
                }
            }
        }
    }

    @Override
    public Optional<EvalSet> findSet(String name, String version) {
        List<EvalSet> rows = jdbc.query(
                "SELECT payload FROM " + setTable + " WHERE name=? AND version=?",
                (rs, i) -> fromJson(rs.getString(1), EvalSet.class), name, version);
        return rows.stream().findFirst();
    }

    @Override
    public List<EvalSet> listSets() {
        List<EvalSet> rows = jdbc.query("SELECT payload FROM " + setTable + " ORDER BY created_at DESC",
                (rs, i) -> fromJson(rs.getString(1), EvalSet.class));
        rows.sort(Comparator.comparing(EvalSet::getCreatedAt).reversed());
        return rows;
    }

    @Override
    public void saveReport(EvalReport report) {
        jdbc.update("INSERT INTO " + reportTable +
                        " (id, set_name, set_version, version, judger, scenario, metrics_json, payload, created_at) " +
                        "VALUES (?,?,?,?,?,?,?,?,?)",
                report.getId(), report.getSetName(), report.getSetVersion(), report.getVersion(),
                report.getJudger(), report.getScenario(),
                json(report.getMetrics()), json(report), Timestamp.from(report.getCreatedAt()));
    }

    @Override
    public Optional<EvalReport> findReport(String id) {
        List<EvalReport> rows = jdbc.query("SELECT payload FROM " + reportTable + " WHERE id=?",
                (rs, i) -> fromJson(rs.getString(1), EvalReport.class), id);
        return rows.stream().findFirst();
    }

    @Override
    public List<EvalReport> listReports() {
        List<EvalReport> rows = jdbc.query("SELECT payload FROM " + reportTable + " ORDER BY created_at DESC",
                (rs, i) -> fromJson(rs.getString(1), EvalReport.class));
        rows.sort(Comparator.comparing(EvalReport::getCreatedAt).reversed());
        return rows;
    }

    @Override
    public void saveGateResult(GateResult result) {
        jdbc.update("INSERT INTO " + gateTable +
                        " (baseline_id, candidate_id, passed, payload, created_at) VALUES (?,?,?,?,?)",
                result.baselineReportId(), result.candidateReportId(), result.passed(),
                json(result), Timestamp.from(result.createdAt()));
    }

    @Override
    public List<GateResult> listGateResults() {
        List<GateResult> rows = jdbc.query("SELECT payload FROM " + gateTable + " ORDER BY created_at DESC",
                (rs, i) -> fromJson(rs.getString(1), GateResult.class));
        rows.sort(Comparator.comparing(GateResult::createdAt).reversed());
        return rows;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("评测产物序列化失败", e);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            log.error("评测产物反序列化失败 type={}", type.getSimpleName(), e);
            throw new IllegalStateException("评测产物反序列化失败", e);
        }
    }
}
