package com.bank.agent.governance.rbac;

import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.config.ConfigVersionRegistry;
import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.eval.EvalArtifactStore;
import com.bank.agent.governance.eval.EvalGate;
import com.bank.agent.governance.eval.EvalRunRequest;
import com.bank.agent.governance.eval.EvalRunner;
import com.bank.agent.governance.hitl.ApprovalService;
import com.bank.agent.governance.skill.SkillRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 阶段四-4：统一运营平台 API（仅管理端口可达，由 AdminPortIsolationFilter 保证）。
 *
 * <p>聚合配置灰度、评测跑批、技能发布、审计查询、HITL 审批、RBAC 视图。
 * 每个端点用 {@link RequirePermission} 声明所需权限，由 {@link RbacAspect} 统一鉴权。</p>
 */
@RestController
@RequestMapping("/admin/api")
public class AdminPortalController {

    private static final Pattern SAFE_TENANT = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final GovernanceProperties props;
    private final JdbcTemplate jdbc;
    private final ConfigVersionRegistry configRegistry;
    private final SkillRegistry skillRegistry;
    private final EvalArtifactStore evalStore;
    private final EvalRunner evalRunner;
    private final EvalGate evalGate;
    private final ApprovalService approvalService;
    private final RbacGuard guard;
    private final AuditLogger auditLogger;

    public AdminPortalController(GovernanceProperties props, JdbcTemplate jdbc,
                                 ConfigVersionRegistry configRegistry, SkillRegistry skillRegistry,
                                 EvalArtifactStore evalStore, EvalRunner evalRunner, EvalGate evalGate,
                                 ApprovalService approvalService, RbacGuard guard, AuditLogger auditLogger) {
        this.props = props;
        this.jdbc = jdbc;
        this.configRegistry = configRegistry;
        this.skillRegistry = skillRegistry;
        this.evalStore = evalStore;
        this.evalRunner = evalRunner;
        this.evalGate = evalGate;
        this.approvalService = approvalService;
        this.guard = guard;
        this.auditLogger = auditLogger;
    }

    // ===== 概览 =====
    @GetMapping("/overview")
    @RequirePermission(RbacPermission.EVAL_READ)
    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("application", props.getApplication());
        out.put("adminPort", props.getRbac().getAdminPort());
        out.put("currentUser", currentUser());
        out.put("roles", currentRoles());
        out.put("permissions", guard.policy().matrix());
        out.put("configVersion", configRegistry.current().version());
        out.put("skillVersion", skillRegistry.history("qc.contract_review").stream()
                .filter(v -> v.status().name().equals("ACTIVE"))
                .map(com.bank.agent.governance.skill.SkillVersion::version)
                .findFirst().orElse("-"));
        out.put("evalReports", evalStore.listReports().size());
        out.put("gateResults", evalStore.listGateResults().size());
        return out;
    }

    // ===== 审计查询 =====
    @GetMapping("/audit")
    @RequirePermission(RbacPermission.AUDIT_READ)
    public Map<String, Object> audit(@RequestParam(required = false) String tenant,
                                     @RequestParam(required = false) String traceId,
                                     @RequestParam(defaultValue = "100") int limit) {
        String table = auditTable(tenant);
        StringBuilder sql = new StringBuilder("SELECT trace_id, tenant_id, user_id, scenario, action, "
                + "decision, risk, tool_name, latency_ms, created_at FROM " + table + " WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (traceId != null && !traceId.isBlank()) {
            sql.append("AND trace_id = ? ");
            args.add(traceId);
        }
        sql.append("ORDER BY created_at DESC LIMIT ?");
        args.add(limit);
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        return Map.of("table", table, "total", rows.size(), "rows", rows);
    }

    // ===== 配置灰度 =====
    @GetMapping("/config")
    @RequirePermission(RbacPermission.EVAL_READ)
    public Map<String, Object> config() {
        var snapshot = configRegistry.current();
        return Map.of("version", snapshot.version(), "entries", snapshot.entries(),
                "grayTenants", snapshot.grayTenants(), "updatedAt", String.valueOf(snapshot.updatedAt()));
    }

    @PostMapping("/config/publish")
    @RequirePermission(RbacPermission.CONFIG_WRITE)
    public Map<String, Object> publishConfig(@RequestBody Map<String, Object> req) {
        @SuppressWarnings("unchecked")
        Map<String, String> entries = (Map<String, String>) req.getOrDefault("entries", Map.of());
        @SuppressWarnings("unchecked")
        List<String> gray = (List<String>) req.getOrDefault("grayTenants", List.of());
        var snapshot = configRegistry.publish(entries, gray);
        audit("config_published", "version=" + snapshot.version());
        return Map.of("version", snapshot.version(), "grayTenants", snapshot.grayTenants());
    }

    @PostMapping("/config/rollback")
    @RequirePermission(RbacPermission.CONFIG_WRITE)
    public Map<String, Object> rollbackConfig() {
        var snapshot = configRegistry.rollback();
        audit("config_rolled_back", "version=" + snapshot.version());
        return Map.of("version", snapshot.version());
    }

    // ===== 评测 =====
    @GetMapping("/eval/reports")
    @RequirePermission(RbacPermission.EVAL_READ)
    public Object evalReports() {
        return evalStore.listReports();
    }

    /** 报告明细：逐条给出输入转写、期望/实际、违反规则、满足规则与判定理由。 */
    @GetMapping("/eval/reports/{id}")
    @RequirePermission(RbacPermission.EVAL_READ)
    public Object evalReportDetail(@PathVariable String id) {
        return evalStore.findReport(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "报告不存在"));
    }

    /** 评测集清单：人工先确认“到底输入了哪些数据”。 */
    @GetMapping("/eval/sets")
    @RequirePermission(RbacPermission.EVAL_READ)
    public Object evalSets() {
        return evalStore.listSets();
    }

    /** 评测集明细：每条用例的转写正文、期望结论与治理元数据。 */
    @GetMapping("/eval/sets/{name}/{version}")
    @RequirePermission(RbacPermission.EVAL_READ)
    public Object evalSetDetail(@PathVariable String name, @PathVariable String version) {
        return evalStore.findSet(name, version)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "评测集不存在"));
    }

    @GetMapping("/eval/gates")
    @RequirePermission(RbacPermission.EVAL_READ)
    public Object evalGates() {
        return evalStore.listGateResults();
    }

    @PostMapping("/eval/gate")
    @RequirePermission(RbacPermission.EVAL_RUN)
    public Object runGate(@RequestBody Map<String, String> req) {
        var baseline = evalStore.findReport(req.get("baselineId")).orElseThrow();
        var candidate = evalStore.findReport(req.get("candidateId")).orElseThrow();
        var result = evalGate.evaluate(baseline, candidate);
        evalStore.saveGateResult(result);
        return result;
    }

    @PostMapping("/eval/run")
    @RequirePermission(RbacPermission.EVAL_RUN)
    public Object runEval(@RequestBody EvalRunRequest req) {
        var set = evalStore.findSet(req.getSetName(), req.getSetVersion()).orElseThrow();
        var report = evalRunner.run(set, req.getVersion(), req.getJudger());
        evalStore.saveReport(report);
        return report;
    }

    // ===== 技能 =====
    @GetMapping("/skills/{skillId}/versions")
    @RequirePermission(RbacPermission.EVAL_READ)
    public Object skillVersions(@PathVariable String skillId) {
        return skillRegistry.historyView(skillId);
    }

    @PostMapping("/skills/{skillId}/promote/{version}")
    @RequirePermission(RbacPermission.SKILL_PUBLISH)
    public Object promoteSkill(@PathVariable String skillId, @PathVariable String version) {
        var v = skillRegistry.promote(skillId, version);
        audit("skill_promoted", skillId + ":" + v.version());
        return Map.of("version", v.version(), "status", v.status().name());
    }

    @PostMapping("/skills/{skillId}/rollback")
    @RequirePermission(RbacPermission.SKILL_PUBLISH)
    public Object rollbackSkill(@PathVariable String skillId) {
        var v = skillRegistry.rollback(skillId);
        audit("skill_rolled_back", skillId + ":" + v.version());
        return Map.of("version", v.version(), "status", v.status().name());
    }

    // ===== HITL 审批 =====
    @GetMapping("/approvals")
    @RequirePermission(RbacPermission.AUDIT_READ)
    public Object approvals() {
        // 通过审批单号列表接口由调用方逐个查询；这里返回空占位，详情页走 /approvals/{id}
        return Map.of("note", "use /admin/api/approvals/{id} for detail", "rows", List.of());
    }

    @GetMapping("/approvals/{id}")
    @RequirePermission(RbacPermission.AUDIT_READ)
    public ResponseEntity<?> approval(@PathVariable String id) {
        var request = approvalService.find(id);
        return request == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(request);
    }

    @PostMapping("/approvals/{id}/decide")
    @RequirePermission(RbacPermission.APPROVAL_DECIDE)
    public ResponseEntity<?> decide(@PathVariable String id, @RequestBody Map<String, String> req) {
        com.bank.agent.governance.hitl.ApprovalStatus status;
        try {
            status = com.bank.agent.governance.hitl.ApprovalStatus.valueOf(
                    req.get("decision").toUpperCase());
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", "illegal decision"));
        }
        if (status != com.bank.agent.governance.hitl.ApprovalStatus.APPROVED
                && status != com.bank.agent.governance.hitl.ApprovalStatus.REJECTED) {
            return ResponseEntity.badRequest().body(Map.of("error", "only APPROVED/REJECTED allowed"));
        }
        // 身份只从上下文取，禁止请求体自报审批人/角色
        AgentContext ctx = AgentContextHolder.get();
        if (ctx == null) {
            return ResponseEntity.status(401).body(Map.of("error", "missing identity"));
        }
        try {
            var request = approvalService.decide(id, status, ctx.userId(), ctx.roles());
            return ResponseEntity.ok(request);
        } catch (RuntimeException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    // ===== RBAC 视图 =====
    @GetMapping("/rbac")
    @RequirePermission(RbacPermission.RBAC_READ)
    public Map<String, Object> rbac() {
        return Map.of("matrix", guard.policy().matrix(), "currentRoles", currentRoles());
    }

    /** 供越权演示：以指定角色上下文访问（仅 demo 且 allow-role-switch 时开启）。 */
    @PostMapping("/rbac/switch-role")
    public Map<String, Object> switchRole(@RequestBody Map<String, Object> req) {
        if (!props.getRbac().isAllowRoleSwitchForDemo()) {
            return Map.of("error", "role switch disabled", "switched", false);
        }
        AgentContext ctx = AgentContextHolder.get();
        if (ctx == null) {
            return Map.of("error", "missing identity", "switched", false);
        }
        @SuppressWarnings("unchecked")
        List<String> roles = (List<String>) req.getOrDefault("roles", List.of());
        AgentContext switched = new AgentContext(ctx.tenantId(), ctx.userId(), ctx.channel(),
                ctx.sessionId(), roles, ctx.scenario(), ctx.traceId());
        AgentContextHolder.set(switched);
        return Map.of("switched", true, "roles", roles);
    }

    // ===== 内部工具 =====
    private String auditTable(String tenant) {
        if (tenant == null || tenant.isBlank() || !props.getTenant().isEnabled()) {
            return props.getAudit().getTableName();
        }
        if (!SAFE_TENANT.matcher(tenant).matches()) {
            throw new IllegalArgumentException("非法 tenantId: " + tenant);
        }
        String schema = "t_" + tenant.toLowerCase(java.util.Locale.ROOT).replace('-', '_');
        return schema + "." + props.getAudit().getTableName();
    }

    private void audit(String action, String detail) {
        if (auditLogger == null) return;
        auditLogger.record(com.bank.agent.governance.audit.AuditEvent.of(action)
                .decision("ALLOWED")
                .decisionPath("admin portal " + detail));
    }

    private static String currentUser() {
        AgentContext ctx = AgentContextHolder.get();
        return ctx == null ? "anonymous" : ctx.userId();
    }

    private static List<String> currentRoles() {
        AgentContext ctx = AgentContextHolder.get();
        return ctx == null ? List.of() : ctx.roles();
    }
}
