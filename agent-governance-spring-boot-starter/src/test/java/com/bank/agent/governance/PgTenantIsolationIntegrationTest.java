package com.bank.agent.governance;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实 PostgreSQL schema-per-tenant 双层隔离集成测试。
 *
 * 启用方式：设置环境变量 PG_IT_URL（如 jdbc:postgresql://127.0.0.1:5432/contract_qc）
 * 与 PG_IT_USER / PG_IT_PASSWORD；并用 psql 预灌 db/pg-schema-per-tenant.sql
 * （DO $$ 块无法用 JDBC 简单 split 执行）。未设置 PG_IT_URL 时整个类自动跳过，
 * 保证无 PG 环境（CI/单测）正常通过。
 *
 * 验证：
 *  1) 每租户每张带 tenant_id 的表都有 tenant_schema_binding CHECK 约束；
 *  2) RLS 策略含 app.current_tenant + app.current_schema 双条件；
 *  3) 越权写入被拦截（RLS 层 + CHECK 层），正常写入成功。
 *
 * 注意：应用侧由 Hikari 连接池的 connectionInitSql 在连接建立时设置 GUC；
 * 本测试用显式 Connection 在同一会话内 SET + INSERT，模拟同样的会话语义。
 */
class PgTenantIsolationIntegrationTest {

    private static String url, user, pwd;
    private static JdbcTemplate pg;

    @BeforeAll
    static void setUp() {
        url = env("PG_IT_URL", null);
        Assumptions.assumeTrue(url != null && !url.isBlank(),
                "未设置 PG_IT_URL，跳过真实 PG 集成测试");
        user = env("PG_IT_USER", "qc_app");
        pwd = env("PG_IT_PASSWORD", "");
        pg = pg();
        assertEquals(1, pg.queryForObject("SELECT 1", Integer.class));
    }

    private static JdbcTemplate pg() {
        DriverManagerDataSource ds = new DriverManagerDataSource(url, user, pwd);
        ds.setDriverClassName("org.postgresql.Driver");
        return new JdbcTemplate(ds);
    }

    private static JdbcTemplate as(String u, String p) {
        DriverManagerDataSource ds = new DriverManagerDataSource(url, u, p);
        ds.setDriverClassName("org.postgresql.Driver");
        return new JdbcTemplate(ds);
    }

    private static String env(String key, String def) {
        String v = System.getenv(key);
        return v == null || v.isBlank() ? def : v;
    }

    /** 在同一 Connection 会话内设置 GUC 并执行 SQL，保证 set_config 会话级生效。 */
    private static void inSession(String tenant, String schema, String sql) throws SQLException {
        try (Connection c = java.sql.DriverManager.getConnection(url, user, pwd);
             Statement s = c.createStatement()) {
            s.execute("SELECT set_config('app.current_tenant', '" + tenant + "', false), " +
                    "set_config('app.current_schema', '" + schema + "', false)");
            s.execute(sql);
        }
    }

    private static void cleanup(String traceId) {
        // 用 superuser 清理（绕过 RLS），避免测试残留
        JdbcTemplate su = as(env("PG_IT_SUPERUSER", "postgres"),
                env("PG_IT_SUPERPASSWORD", ""));
        su.execute("DELETE FROM t_bank_b.agent_audit_log WHERE trace_id='" + traceId + "'");
    }

    @Test
    void checkConstraintBindsTenantIdPerSchema() {
        List<String> defs = pg.queryForList(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint " +
                "WHERE conname='tenant_schema_binding' AND conrelid::regclass::text LIKE 't_bank_%'",
                String.class);
        assertEquals(10, defs.size(), "2 租户 × 5 张带 tenant_id 的表都应绑定 CHECK");
        assertTrue(defs.stream().allMatch(d -> d.contains("tenant_id IS NOT NULL")),
                "CHECK 必须显式拒绝 NULL");
    }

    @Test
    void rlsPolicyRequiresBothTenantAndSchema() {
        List<String> defs = pg.queryForList(
                "SELECT pg_get_expr(polqual, polrelid) || pg_get_expr(polwithcheck, polrelid) " +
                "FROM pg_policy WHERE polname='tenant_isolation' " +
                "AND polrelid::regclass::text LIKE 't_bank_%'", String.class);
        assertFalse(defs.isEmpty(), "应存在 RLS 策略");
        assertTrue(defs.stream().allMatch(d ->
                        d.contains("app.current_tenant") && d.contains("app.current_schema")),
                "RLS 策略必须同时校验 tenant 与 schema");
    }

    @Test
    void crossSchemaWriteBlockedByRls() {
        // bank-a 会话用全限定名写 t_bank_b：RLS 第二条件（schema 不匹配）应拦截
        assertThrows(SQLException.class, () -> inSession("bank-a", "t_bank_a",
                "INSERT INTO t_bank_b.agent_audit_log (trace_id,tenant_id,action,created_at) " +
                "VALUES ('it-evil-rls','bank-a','evil',now())"),
                "跨 schema 写入应被 RLS 拦截");
    }

    @Test
    void wrongTenantIdBlockedByCheckEvenForSuperuser() {
        // superuser 绕过 RLS，此时只有 CHECK 约束能拦 tenant_id 不匹配
        String su = env("PG_IT_SUPERUSER", "postgres");
        String sp = env("PG_IT_SUPERPASSWORD", "");
        JdbcTemplate superPg = as(su, sp);
        Assumptions.assumeTrue(canConnect(superPg), "superuser 连接不可用，跳过 CHECK 单独验证");
        assertThrows(Exception.class, () -> superPg.execute(
                "INSERT INTO t_bank_b.agent_audit_log (trace_id,tenant_id,action,created_at) " +
                "VALUES ('it-evil-chk','bank-a','evil',now())"),
                "绕过 RLS 后 tenant_id 不匹配仍应被 CHECK 拦截");
    }

    private static boolean canConnect(JdbcTemplate t) {
        try {
            return Integer.valueOf(1).equals(t.queryForObject("SELECT 1", Integer.class));
        } catch (Exception e) {
            return false;
        }
    }

    @Test
    void normalWriteSucceeds() throws Exception {
        cleanup("it-ok");
        // 写入与查询在同一会话（设 GUC），模拟应用连接池的连接语义
        try (Connection c = java.sql.DriverManager.getConnection(url, user, pwd);
             Statement s = c.createStatement()) {
            s.execute("SELECT set_config('app.current_tenant', 'bank-b', false), " +
                    "set_config('app.current_schema', 't_bank_b', false)");
            s.execute("INSERT INTO t_bank_b.agent_audit_log (trace_id,tenant_id,action,created_at) " +
                    "VALUES ('it-ok','bank-b','qc_completed',now())");
            try (var rs = s.executeQuery(
                    "SELECT count(*) FROM t_bank_b.agent_audit_log WHERE trace_id='it-ok'")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1), "本租户正常写入应成功且可见");
            }
        }
        cleanup("it-ok");
    }
}
