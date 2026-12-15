package com.bank.agent.governance.skill;

import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SkillsHub 管理端：技能版本发布、灰度、转正、回滚与生效版本查看。
 * 生产需置于独立管理端口 + RBAC 之后（阶段四-4），禁止对客暴露。
 */
@RestController
@RequestMapping("/agent/governance/skills")
public class SkillAdminController {

    private final SkillRegistry registry;

    public SkillAdminController(SkillRegistry registry) {
        this.registry = registry;
    }

    /** 查看某租户当前生效版本；不传 tenantId 时取当前上下文租户。 */
    @GetMapping("/{skillId}/effective")
    public Map<String, Object> effective(@PathVariable String skillId,
                                         @RequestParam(required = false) String tenantId) {
        return registry.effective(skillId, resolveTenant(tenantId));
    }

    @GetMapping("/{skillId}/versions")
    public List<Map<String, Object>> versions(@PathVariable String skillId) {
        return registry.historyView(skillId);
    }

    /** 发布新版本（全量或灰度）。 */
    @PostMapping("/{skillId}/publish")
    public ResponseEntity<?> publish(@PathVariable String skillId,
                                     @RequestBody PublishRequest req) {
        try {
            SkillRuleSpec spec = new SkillRuleSpec(
                    req.mandatory(), req.forbidden(), req.promptTemplate(), req.description());
            SkillVersion v = registry.publish(skillId, spec, req.grayTenants(),
                    req.gateReportId(), req.gatePassed(), resolveUser());
            return ResponseEntity.ok(Map.of("skillId", skillId, "version", v.version(),
                    "status", v.status().name()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** 灰度转正。 */
    @PostMapping("/{skillId}/{version}/promote")
    public ResponseEntity<?> promote(@PathVariable String skillId, @PathVariable String version) {
        try {
            SkillVersion v = registry.promote(skillId, version);
            return ResponseEntity.ok(Map.of("skillId", skillId, "version", v.version(),
                    "status", v.status().name()));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** 回滚到上一稳定版本。 */
    @PostMapping("/{skillId}/rollback")
    public ResponseEntity<?> rollback(@PathVariable String skillId) {
        try {
            SkillVersion v = registry.rollback(skillId);
            return ResponseEntity.ok(Map.of("skillId", skillId, "version", v.version(),
                    "status", v.status().name(), "rolledBack", true));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** 强制从存储重载快照（多 Pod 排障用）。 */
    @PostMapping("/reload")
    public Map<String, Object> reload() {
        registry.reload();
        return Map.of("reloaded", true);
    }

    private static String resolveTenant(String explicit) {
        if (explicit != null && !explicit.isBlank()) return explicit;
        AgentContext ctx = AgentContextHolder.get();
        return ctx == null ? null : ctx.tenantId();
    }

    private static String resolveUser() {
        AgentContext ctx = AgentContextHolder.get();
        return ctx == null ? "admin" : ctx.userId();
    }

    public record PublishRequest(
            Map<String, List<String>> mandatory,
            Map<String, String> forbidden,
            String promptTemplate,
            String description,
            List<String> grayTenants,
            String gateReportId,
            boolean gatePassed) {}
}
