package com.bank.agent.governance.memory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 默认三层记忆存储：STM 走 Redis（demo 内存实现 / prod 真实 Redis 均可），
 * LTM 与 UserProfile 走 JDBC（H2/PG 方言自适应）。全部带 tenantId 隔离。
 *
 * <p>pgvector 不可用时按 FinX 的降级策略走关键词召回（空格/字序列匹配 + 重要性加权），
 * 不引入额外依赖。</p>
 */
public class DefaultMemoryStore implements MemoryStore {

    private static final Logger log = LoggerFactory.getLogger(DefaultMemoryStore.class);

    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final String keyPrefix;
    private final Duration stmTtl;
    private final boolean pg;

    public DefaultMemoryStore(StringRedisTemplate redis, JdbcTemplate jdbc, ObjectMapper mapper,
                              String keyPrefix, Duration stmTtl) {
        this.redis = redis;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.keyPrefix = keyPrefix;
        this.stmTtl = stmTtl;
        this.pg = detectPg(jdbc);
        initSchema();
    }

    private static boolean detectPg(JdbcTemplate jdbc) {
        try {
            String name = jdbc.execute((java.sql.Connection c) ->
                    c.getMetaData().getDatabaseProductName());
            return name != null && name.toLowerCase().contains("postgres");
        } catch (Exception e) {
            return false;
        }
    }

    private void initSchema() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS agent_memory_ltm ("
                    + "id VARCHAR(64) NOT NULL PRIMARY KEY,"
                    + "tenant_id VARCHAR(64) NOT NULL,"
                    + "user_id VARCHAR(64) NOT NULL,"
                    + "session_id VARCHAR(128),"
                    + "role VARCHAR(16),"
                    + "content TEXT NOT NULL,"
                    + "importance DOUBLE NOT NULL DEFAULT 0,"
                    + "created_at TIMESTAMP NOT NULL)");
            jdbc.execute("CREATE INDEX IF NOT EXISTS idx_agent_memory_ltm_tenant "
                    + "ON agent_memory_ltm(tenant_id, user_id)");
            jdbc.execute("CREATE TABLE IF NOT EXISTS agent_user_profile ("
                    + "tenant_id VARCHAR(64) NOT NULL,"
                    + "user_id VARCHAR(64) NOT NULL,"
                    + "payload CLOB NOT NULL,"
                    + "updated_at TIMESTAMP NOT NULL,"
                    + "PRIMARY KEY (tenant_id, user_id))");
            log.info("三层记忆表已就绪 dialect={}", pg ? "postgres" : "h2");
        } catch (Exception e) {
            log.warn("三层记忆表初始化失败（将退化为仅 STM）: {}", e.getMessage());
        }
    }

    private String stmKey(String tenantId, String sessionId) {
        return keyPrefix + "stm:" + safe(tenantId) + ":" + safe(sessionId);
    }

    private static String safe(String s) {
        return s == null ? "anon" : s.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    @Override
    public void appendShortTerm(MemoryMessage message) {
        if (redis == null || message.getSessionId() == null) return;
        try {
            String key = stmKey(message.getTenantId(), message.getSessionId());
            redis.opsForList().rightPush(key, toJson(message));
            redis.expire(key, stmTtl);
        } catch (Exception e) {
            log.warn("STM 写入失败（不影响主流程）: {}", e.getMessage());
        }
    }

    @Override
    public List<MemoryMessage> readShortTerm(String tenantId, String sessionId, int limit) {
        if (redis == null || sessionId == null) return List.of();
        try {
            String key = stmKey(tenantId, sessionId);
            Long size = redis.opsForList().size(key);
            if (size == null || size == 0) return List.of();
            long from = Math.max(0, size - limit);
            List<String> values = redis.opsForList().range(key, from, size - 1);
            if (values == null) return List.of();
            List<MemoryMessage> out = new ArrayList<>();
            for (String v : values) {
                MemoryMessage m = fromJson(v, MemoryMessage.class);
                if (m != null) out.add(m);
            }
            return out;
        } catch (Exception e) {
            log.warn("STM 读取失败: {}", e.getMessage());
            return List.of();
        }
    }

    @Override
    public void saveLongTerm(MemoryMessage message) {
        if (message.getContent() == null || message.getContent().isBlank()) return;
        String sql = "MERGE INTO agent_memory_ltm (id,tenant_id,user_id,session_id,role,content,importance,created_at) "
                + "KEY(id) VALUES (?,?,?,?,?,?,?,?)";
        if (pg) {
            sql = "INSERT INTO agent_memory_ltm (id,tenant_id,user_id,session_id,role,content,importance,created_at) "
                    + "VALUES (?,?,?,?,?,?,?,?) ON CONFLICT (id) DO UPDATE SET "
                    + "content=EXCLUDED.content, importance=EXCLUDED.importance";
        }
        try {
            jdbc.update(sql,
                    message.getId(), message.getTenantId(), message.getUserId(),
                    message.getSessionId(), message.getRole(), message.getContent(),
                    message.getImportance(),
                    message.getCreatedAt() == null ? java.sql.Timestamp.from(Instant.now())
                            : java.sql.Timestamp.from(message.getCreatedAt()));
        } catch (Exception e) {
            log.warn("LTM 写入失败: {}", e.getMessage());
        }
    }

    @Override
    public List<MemoryMessage> recallLongTerm(String tenantId, String userId, String query, int limit) {
        if (query == null || query.isBlank()) return List.of();
        List<MemoryMessage> candidates;
        try {
            candidates = jdbc.query(
                    "SELECT id,tenant_id,user_id,session_id,role,content,importance,created_at "
                            + "FROM agent_memory_ltm WHERE tenant_id=? AND user_id=? ORDER BY created_at DESC LIMIT 200",
                    (rs, n) -> {
                        MemoryMessage m = new MemoryMessage();
                        m.setId(rs.getString("id"));
                        m.setTenantId(rs.getString("tenant_id"));
                        m.setUserId(rs.getString("user_id"));
                        m.setSessionId(rs.getString("session_id"));
                        m.setRole(rs.getString("role"));
                        m.setContent(rs.getString("content"));
                        m.setImportance(rs.getDouble("importance"));
                        java.sql.Timestamp ts = rs.getTimestamp("created_at");
                        m.setCreatedAt(ts == null ? null : ts.toInstant());
                        return m;
                    }, tenantId, userId);
        } catch (Exception e) {
            log.warn("LTM 召回失败: {}", e.getMessage());
            return List.of();
        }
        String normalized = normalize(query);
        List<Map.Entry<MemoryMessage, Double>> scored = new ArrayList<>();
        for (MemoryMessage m : candidates) {
            double hit = overlap(normalized, normalize(m.getContent() == null ? "" : m.getContent()));
            if (hit > 0) {
                scored.add(Map.entry(m, hit + m.getImportance()));
            }
        }
        scored.sort(Comparator.comparingDouble(Map.Entry<MemoryMessage, Double>::getValue).reversed());
        List<MemoryMessage> out = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, scored.size()); i++) out.add(scored.get(i).getKey());
        return out;
    }

    private static String normalize(String s) {
        return s == null ? "" : s.toLowerCase().replaceAll("\\s+", "");
    }

    /** 基于 2-gram 的中文友好重叠度，0~1。 */
    private static double overlap(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        Map<String, Integer> grams = new LinkedHashMap<>();
        for (int i = 0; i + 2 <= a.length(); i++) {
            String g = a.substring(i, i + 2);
            grams.merge(g, 1, Integer::sum);
        }
        int hit = 0, total = 0;
        for (Map.Entry<String, Integer> e : grams.entrySet()) {
            total += e.getValue();
            int inB = 0;
            for (int i = 0; i + 2 <= b.length(); i++) {
                if (e.getKey().equals(b.substring(i, i + 2))) inB++;
            }
            hit += Math.min(e.getValue(), inB);
        }
        return total == 0 ? 0 : (double) hit / total;
    }

    @Override
    public void saveProfile(UserProfile profile) {
        if (profile == null || profile.getUserId() == null) return;
        profile.setUpdatedAt(Instant.now().toString());
        String json = toJson(profile);
        String merge = pg
                ? "INSERT INTO agent_user_profile (tenant_id,user_id,payload,updated_at) VALUES (?,?,?,?) "
                        + "ON CONFLICT (tenant_id,user_id) DO UPDATE SET payload=EXCLUDED.payload, updated_at=EXCLUDED.updated_at"
                : "MERGE INTO agent_user_profile (tenant_id,user_id,payload,updated_at) KEY(tenant_id,user_id) VALUES (?,?,?,?)";
        try {
            jdbc.update(merge, profile.getTenantId(), profile.getUserId(), json,
                    java.sql.Timestamp.from(Instant.parse(profile.getUpdatedAt())));
        } catch (Exception e) {
            log.warn("UserProfile 写入失败: {}", e.getMessage());
        }
    }

    @Override
    public UserProfile loadProfile(String tenantId, String userId) {
        try {
            List<String> rows = jdbc.query(
                    "SELECT payload FROM agent_user_profile WHERE tenant_id=? AND user_id=?",
                    (rs, n) -> rs.getString("payload"), tenantId, userId);
            if (rows.isEmpty()) return new UserProfile();
            UserProfile p = fromJson(rows.get(0), UserProfile.class);
            return p == null ? new UserProfile() : p;
        } catch (Exception e) {
            log.warn("UserProfile 读取失败: {}", e.getMessage());
            return new UserProfile();
        }
    }

    private String toJson(Object o) {
        try { return mapper.writeValueAsString(o); }
        catch (JsonProcessingException e) { return "{}"; }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try { return mapper.readValue(json, type); }
        catch (Exception e) { return null; }
    }
}
