package com.bank.agent.governance;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.skill.JdbcSkillArtifactStore;
import com.bank.agent.governance.skill.SkillRegistry;
import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.agent.governance.skill.SkillVersion;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SkillsHub 核心逻辑测试：基线、全量发布、灰度隔离、转正、回滚、门禁拦截、内容幂等。
 * 用 H2 内存库跑真实存储，Redis 仅用接口 mock（publish 广播走 mock，不影响断言）。
 */
class SkillRegistryTest {

    private JdbcTemplate jdbc;
    private SkillRegistry registry;
    private GovernanceProperties.SkillHub props;

    private static final SkillRuleSpec V1 = new SkillRuleSpec(
            Map.of("IDENTITY_CHECK", List.of("本人"), "RISK_DISCLOSURE", List.of("风险")),
            Map.of("保本保息", "承诺本金安全"),
            "质检：{{TRANSCRIPT}}", "基线");

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:skillhub_" + System.nanoTime() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE agent_skill_version (skill_id VARCHAR(128) NOT NULL, " +
                "version VARCHAR(64) NOT NULL, spec_json TEXT NOT NULL, status VARCHAR(16) NOT NULL, " +
                "gray_tenants VARCHAR(1024), gate_report_id VARCHAR(64), gate_passed BOOLEAN NOT NULL, " +
                "published_by VARCHAR(64), created_at TIMESTAMP NOT NULL, PRIMARY KEY (skill_id, version))");
        props = new GovernanceProperties.SkillHub();
        props.setRefreshEnabled(false);
        props.setRequireGate(true);
        // refreshEnabled=false 不订阅容器；broadcast 对 Redis 缺失做了容错吞异常，
        // 故测试无需真实/模拟 Redis（规避 Java 24 + Mockito inline mock 具体类的兼容问题）。
        registry = new SkillRegistry(new JdbcSkillArtifactStore(jdbc, new ObjectMapper(),
                "agent_skill_version"), null, null, new ObjectMapper(), props);
        registry.start();
    }

    @Test
    void bootstrapCreatesV1Active() {
        SkillVersion v = registry.bootstrap("qc", V1, "tester");
        assertEquals("v1", v.version());
        assertEquals(SkillVersion.Status.ACTIVE, v.status());
        assertEquals("v1", registry.resolve("qc", "bank-a").orElseThrow().version());
        assertEquals("v1", registry.resolve("qc", "bank-b").orElseThrow().version());
    }

    @Test
    void gateRequiredBlocksUngatedPublish() {
        registry.bootstrap("qc", V1, "tester");
        SkillRuleSpec v2 = new SkillRuleSpec(V1.mandatory(),
                plus(V1.forbidden(), "稳赚", "承诺收益"), V1.promptTemplate(), "候选");
        assertThrows(IllegalStateException.class, () ->
                registry.publish("qc", v2, List.of(), null, false, "tester"));
    }

    @Test
    void grayVersionOnlyAppliesToListedTenants() {
        registry.bootstrap("qc", V1, "tester");
        SkillRuleSpec v2 = new SkillRuleSpec(V1.mandatory(),
                plus(V1.forbidden(), "稳赚", "承诺收益"), V1.promptTemplate(), "候选");
        SkillVersion gray = registry.publish("qc", v2, List.of("bank-a"), "report-1", true, "tester");
        assertEquals(SkillVersion.Status.GRAY, gray.status());
        assertEquals("v2", registry.resolve("qc", "bank-a").orElseThrow().version());
        assertEquals("v1", registry.resolve("qc", "bank-b").orElseThrow().version(),
                "灰度名单外租户应继续用稳定版");
    }

    @Test
    void promoteMakesGrayActiveAndArchivesOld() {
        registry.bootstrap("qc", V1, "tester");
        SkillRuleSpec v2 = new SkillRuleSpec(V1.mandatory(),
                plus(V1.forbidden(), "稳赚", "承诺收益"), V1.promptTemplate(), "候选");
        registry.publish("qc", v2, List.of("bank-a"), "report-1", true, "tester");
        registry.promote("qc", "v2");
        assertEquals("v2", registry.resolve("qc", "bank-b").orElseThrow().version());
        assertEquals(SkillVersion.Status.ARCHIVED,
                registry.history("qc").stream().filter(v -> v.version().equals("v1")).findFirst()
                        .orElseThrow().status());
    }

    @Test
    void rollbackRestoresPreviousActive() {
        registry.bootstrap("qc", V1, "tester");
        SkillRuleSpec v2 = new SkillRuleSpec(V1.mandatory(),
                plus(V1.forbidden(), "稳赚", "承诺收益"), V1.promptTemplate(), "候选");
        registry.publish("qc", v2, List.of(), "report-1", true, "tester");
        assertEquals("v2", registry.resolve("qc", "bank-a").orElseThrow().version());
        SkillVersion back = registry.rollback("qc");
        assertEquals("v1", back.version());
        assertEquals("v1", registry.resolve("qc", "bank-a").orElseThrow().version());
    }

    @Test
    void duplicateContentDoesNotCreateNewVersion() {
        registry.bootstrap("qc", V1, "tester");
        SkillVersion again = registry.publish("qc", V1, List.of(), "report-x", true, "tester");
        assertEquals("v1", again.version(), "相同内容应复用现有版本");
        assertEquals(1, registry.history("qc").size());
    }

    private static Map<String, String> plus(Map<String, String> base, String k, String v) {
        var m = new java.util.LinkedHashMap<>(base);
        m.put(k, v);
        return m;
    }
}
