package com.bank.agent.governance;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.tenant.TenantRoutingDataSource;
import com.bank.agent.governance.tenant.TenantSchemaResolver;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 阶段三数据源路由集成测试。
 *
 * 用 H2 文件库模拟「每租户一个独立物理库」（与 PG schema-per-tenant 等价的隔离语义）：
 * 两个 HikariDataSource 指向不同 db 文件，TenantRoutingDataSource 按上下文路由。
 * 验证：租户写入互不可见、重启（重建连接池指向同一文件）后数据仍在。
 *
 * 真实 PG 环境只需把 H2 JDBC URL 换成 PG URL + connectionInitSql 设 search_path，路由逻辑不变。
 */
class TenantRoutingIntegrationTest {

    /** 每次运行用唯一目录，保证测试幂等（避免上次残留的 H2 文件导致主键冲突）。 */
    private static final Path DIR = Path.of(System.getProperty("java.io.tmpdir"),
            "gov-tenant-it-" + java.util.UUID.randomUUID().toString().substring(0, 8));

    @AfterEach
    void clear() {
        AgentContextHolder.clear();
    }

    private GovernanceProperties.Tenant tenantProps() {
        var p = new GovernanceProperties.Tenant();
        p.setEnabled(true);
        p.setSchemaPrefix("t_");
        p.setDefaultSchema("public");
        p.setTenants(List.of("bank-a", "bank-b"));
        p.setFailClosed(true);
        return p;
    }

    private HikariDataSource h2(String db) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl("jdbc:h2:file:" + DIR.resolve(db) + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUsername("sa");
        ds.setPassword("");
        ds.setMaximumPoolSize(4);
        ds.setPoolName("it-" + db);
        return ds;
    }

    @Test
    void tenantWritesArePhysicallyIsolated() throws Exception {
        Files.createDirectories(DIR);
        var props = tenantProps();
        TenantSchemaResolver resolver = new TenantSchemaResolver(props);

        Map<String, javax.sql.DataSource> sources = new LinkedHashMap<>();
        sources.put("public", h2("public"));
        sources.put("t_bank_a", h2("t_bank_a"));
        sources.put("t_bank_b", h2("t_bank_b"));

        TenantRoutingDataSource routing =
                new TenantRoutingDataSource(resolver, sources, sources.get("public"), "public");
        JdbcTemplate jdbc = new JdbcTemplate(routing);

        // 两个物理库各自建表
        new JdbcTemplate(sources.get("t_bank_a")).execute(
                "CREATE TABLE IF NOT EXISTS agent_audit_log (id INT PRIMARY KEY, tenant_id VARCHAR(32), note VARCHAR(64))");
        new JdbcTemplate(sources.get("t_bank_b")).execute(
                "CREATE TABLE IF NOT EXISTS agent_audit_log (id INT PRIMARY KEY, tenant_id VARCHAR(32), note VARCHAR(64))");

        // 以 bank-a 身份写入
        AgentContextHolder.set(new AgentContext("bank-a", "u1", "web", "s1",
                List.of("QC"), "contract_callback_qc", "t1"));
        jdbc.update("INSERT INTO agent_audit_log VALUES (1, 'bank-a', 'secret-a')");

        // 以 bank-b 身份写入
        AgentContextHolder.set(new AgentContext("bank-b", "u1", "web", "s2",
                List.of("QC"), "contract_callback_qc", "t2"));
        jdbc.update("INSERT INTO agent_audit_log VALUES (1, 'bank-b', 'secret-b')");

        // bank-b 读取：只能看到自己的数据，看不到 bank-a
        AgentContextHolder.set(new AgentContext("bank-b", "u1", "web", "s3",
                List.of("QC"), "contract_callback_qc", "t3"));
        List<String> notesB = jdbc.queryForList(
                "SELECT note FROM agent_audit_log", String.class);
        assertEquals(List.of("secret-b"), notesB, "bank-b 不应读到 bank-a 的数据");

        // bank-a 读取：只能看到自己的数据
        AgentContextHolder.set(new AgentContext("bank-a", "u1", "web", "s4",
                List.of("QC"), "contract_callback_qc", "t4"));
        List<String> notesA = jdbc.queryForList(
                "SELECT note FROM agent_audit_log", String.class);
        assertEquals(List.of("secret-a"), notesA, "bank-a 不应读到 bank-b 的数据");

        // 模拟重启：关闭原连接池，用同样的文件重新建池，数据仍在（真实持久化）
        sources.values().forEach(src -> ((HikariDataSource) src).close());
        Map<String, javax.sql.DataSource> reopened = new LinkedHashMap<>();
        reopened.put("public", h2("public"));
        reopened.put("t_bank_a", h2("t_bank_a"));
        reopened.put("t_bank_b", h2("t_bank_b"));
        JdbcTemplate jdbcAfterRestart = new JdbcTemplate(
                new TenantRoutingDataSource(resolver, reopened, reopened.get("public"), "public"));
        AgentContextHolder.set(new AgentContext("bank-a", "u1", "web", "s5",
                List.of("QC"), "contract_callback_qc", "t5"));
        String afterRestart = jdbcAfterRestart.queryForObject(
                "SELECT note FROM agent_audit_log WHERE id=1", String.class);
        assertEquals("secret-a", afterRestart, "重启后数据应持久化保留");

        reopened.values().forEach(src -> ((HikariDataSource) src).close());
    }
}
