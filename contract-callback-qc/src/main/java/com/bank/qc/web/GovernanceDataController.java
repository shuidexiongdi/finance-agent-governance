package com.bank.qc.web;

import com.bank.agent.governance.config.ConfigVersionRegistry;
import com.bank.agent.governance.memory.MemoryService;
import org.springframework.beans.factory.ObjectProvider;
import com.bank.qc.config.InMemoryRedisConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 治理数据只读查询接口（demo 演示用）。
 * 生产环境应改为治理平台独立端口 + RBAC，且审计数据从归档库/日志平台查询。
 */
@RestController
@RequestMapping("/api/governance/data")
@Profile("demo")
public class GovernanceDataController {

    private final JdbcTemplate jdbc;
    private final InMemoryRedisConfig.Store store;
    private final ConfigVersionRegistry configRegistry;
    private final ObjectMapper objectMapper;
    private final MemoryService memoryService;
    private final com.bank.agent.governance.config.GovernanceProperties governanceProps;
    private final com.bank.agent.governance.memory.Tokenizer tokenizer;

    public GovernanceDataController(JdbcTemplate jdbc,
                                    InMemoryRedisConfig.Store store,
                                    ConfigVersionRegistry configRegistry,
                                    ObjectMapper objectMapper,
                                    ObjectProvider<MemoryService> memoryService,
                                    com.bank.agent.governance.config.GovernanceProperties governanceProps,
                                    com.bank.agent.governance.memory.Tokenizer tokenizer) {
        this.jdbc = jdbc;
        this.store = store;
        this.configRegistry = configRegistry;
        this.objectMapper = objectMapper;
        this.memoryService = memoryService.getIfAvailable();
        this.governanceProps = governanceProps;
        this.tokenizer = tokenizer;
    }

    /**
     * 真实读取链路观测：直接调用 MemoryService.load()，展示给定 query 时实际
     * 召回的 STM/LTM/画像，以及真正注入 prompt 的文本。用于端到端验证"读取→召回→注入"。
     */
    @GetMapping("/memory/recall")
    public Map<String, Object> recall(@RequestParam(defaultValue = "bank-a") String tenant,
                                      @RequestParam(defaultValue = "alice") String user,
                                      @RequestParam(defaultValue = "s1") String session,
                                      @RequestParam(defaultValue = "基金") String query) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (memoryService == null) {
            out.put("error", "MemoryService 未启用");
            return out;
        }
        MemoryService.MemoryContext ctx = memoryService.load(tenant, user, session, query);
        out.put("query", query);
        out.put("empty", ctx.isEmpty());
        out.put("shortTermCount", ctx.getShortTerm().size());
        out.put("longTermCount", ctx.getLongTerm().size());
        out.put("longTerm", ctx.getLongTerm().stream().map(m -> Map.of(
                "content", m.getContent() == null ? "" : m.getContent(),
                "importance", m.getImportance())));
        out.put("profile", ctx.getProfile() == null ? null : Map.of(
                "dynamicAttrs", ctx.getProfile().getDynamicAttrs(),
                "behavior", ctx.getProfile().getBehavior(),
                "tags", ctx.getProfile().getTags()));
        int charBudget = governanceProps.getMemory().effectiveMemoryChars();
        String fullText = ctx.toPromptText();
        out.put("promptText", fullText);
        out.put("promptTextChars", fullText.length());

        String budgetedText;
        if (memoryService != null && governanceProps.getMemory().isTokenBudgetEnabled()) {
            // 新路径：分层 token 预算 + 可观测统计
            com.bank.agent.governance.memory.MemoryBudget budget = memoryService.createBudget();
            budgetedText = ctx.toPromptText(budget, tokenizer);
            out.put("budgetMode", "token-layered");
            out.put("budgetStats", budget.toStatsMap());
        } else {
            // 旧路径：单一字符预算
            budgetedText = ctx.toPromptText(charBudget);
            out.put("budgetMode", "char-legacy");
        }
        out.put("budgetChars", charBudget);
        out.put("injectedText", budgetedText);
        out.put("injectedChars", budgetedText.length());
        out.put("injectedTokens", tokenizer.count(budgetedText));
        return out;
    }

    /** 三层记忆：STM（内存 Redis 列表）、LTM、UserProfile。 */
    @GetMapping("/memory")
    public Map<String, Object> memory(@RequestParam(defaultValue = "bank-a") String tenant,
                                      @RequestParam(defaultValue = "alice") String user) {
        Map<String, Object> out = new LinkedHashMap<>();
        // STM：从内存 Redis 的 list 前缀读取
        List<Map<String, Object>> stm = new ArrayList<>();
        store.listsByPrefix("agent:memory:stm:").values().forEach(v -> {
            for (String item : v) {
                try { stm.add(objectMapper.readValue(item, Map.class)); } catch (Exception ignored) {}
            }
        });
        out.put("shortTermCount", stm.size());
        out.put("shortTerm", stm.size() > 20 ? stm.subList(stm.size() - 20, stm.size()) : stm);
        // LTM
        List<Map<String, Object>> ltm = jdbc.queryForList(
                "SELECT tenant_id,user_id,session_id,content,importance,created_at FROM agent_memory_ltm "
                        + "WHERE tenant_id=? ORDER BY created_at DESC LIMIT 50", tenant);
        out.put("longTermCount", ltm.size());
        out.put("longTerm", ltm);
        // UserProfile
        List<Map<String, Object>> profiles = jdbc.queryForList(
                "SELECT tenant_id,user_id,payload,updated_at FROM agent_user_profile WHERE tenant_id=?", tenant);
        out.put("profiles", profiles);
        return out;
    }

    /** 审计日志，可按 traceId / tenant / scenario 过滤。 */
    @GetMapping("/audit")
    public Map<String, Object> audit(
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) String tenant,
            @RequestParam(required = false) String scenario,
            @RequestParam(defaultValue = "100") int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, trace_id, tenant_id, user_id, channel, session_id, scenario, action, " +
                "intent_id, decision_path, skill_id, tool_name, args_digest, result_digest, " +
                "risk, latency_ms, tokens, model, decision, created_at FROM agent_audit_log WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (traceId != null && !traceId.isBlank()) {
            sql.append("AND trace_id = ? "); args.add(traceId);
        }
        if (tenant != null && !tenant.isBlank()) {
            sql.append("AND tenant_id = ? "); args.add(tenant);
        }
        if (scenario != null && !scenario.isBlank()) {
            sql.append("AND scenario = ? "); args.add(scenario);
        }
        sql.append("ORDER BY id DESC LIMIT ?"); args.add(limit);
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        return Map.of("total", rows.size(), "rows", rows);
    }

    /** 评测样本。 */
    @GetMapping("/eval")
    public Map<String, Object> eval(@RequestParam(defaultValue = "100") int limit) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, scenario, tenant_id, query, intent_id, expected_skill, actual_skill, " +
                "success, compliance_reject, risk, latency_ms, cost, created_at " +
                "FROM agent_eval_sample ORDER BY id DESC LIMIT ?", limit);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM agent_eval_sample", Long.class);
        return Map.of("total", total, "rows", rows);
    }

    /** 三级权限策略。 */
    @GetMapping("/acl")
    public Map<String, Object> acl() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userRoles", jdbc.queryForList(
                "SELECT tenant_id, user_id, role, created_at FROM acl_user_role ORDER BY tenant_id, user_id"));
        out.put("agentPolicy", jdbc.queryForList(
                "SELECT tenant_id, agent_id, mode, updated_at FROM acl_agent_policy ORDER BY tenant_id, agent_id"));
        out.put("skillPolicy", jdbc.queryForList(
                "SELECT tenant_id, agent_id, skill_id, mode, updated_at FROM acl_skill_policy " +
                "ORDER BY tenant_id, agent_id, skill_id"));
        return out;
    }

    /** 审批单列表（从内存 Redis 读取 agent:hitl:req:*）。 */
    @GetMapping("/approvals")
    public Map<String, Object> approvals() {
        List<Map<String, Object>> rows = new ArrayList<>();
        store.valuesByPrefix("agent:hitl:req:").values().forEach(json -> {
            try {
                rows.add(objectMapper.readValue(json, Map.class));
            } catch (Exception e) {
                rows.add(Map.of("error", "反序列化失败", "raw", json));
            }
        });
        rows.sort((a, b) -> String.valueOf(b.getOrDefault("createdAt", ""))
                .compareTo(String.valueOf(a.getOrDefault("createdAt", ""))));
        return Map.of("total", rows.size(), "rows", rows);
    }

    /** 配置版本：当前快照 + 历史版本（从内存 Redis 读取 agent:governance:config:*）。 */
    @GetMapping("/config")
    public Map<String, Object> config() {
        Map<String, Object> out = new LinkedHashMap<>();
        var snapshot = configRegistry.current();
        out.put("current", Map.of(
                "version", snapshot.version(),
                "keys", snapshot.entries().keySet(),
                "grayTenants", snapshot.grayTenants(),
                "updatedAt", String.valueOf(snapshot.updatedAt())));
        List<Map<String, Object>> versions = new ArrayList<>();
        store.hashesByPrefix("agent:governance:config:").forEach((key, hash) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", key);
            item.put("entries", hash);
            versions.add(item);
        });
        out.put("versions", versions);
        return out;
    }

    /** 概览：各表计数。 */
    @GetMapping("/summary")
    public Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("audit", jdbc.queryForObject("SELECT COUNT(*) FROM agent_audit_log", Long.class));
        out.put("eval", jdbc.queryForObject("SELECT COUNT(*) FROM agent_eval_sample", Long.class));
        out.put("aclUserRole", jdbc.queryForObject("SELECT COUNT(*) FROM acl_user_role", Long.class));
        out.put("aclSkillPolicy", jdbc.queryForObject("SELECT COUNT(*) FROM acl_skill_policy", Long.class));
        out.put("approvals", store.valuesByPrefix("agent:hitl:req:").size());
        out.put("configVersions", store.hashesByPrefix("agent:governance:config:").size());
        out.put("currentConfigVersion", configRegistry.current().version());
        return out;
    }
}
