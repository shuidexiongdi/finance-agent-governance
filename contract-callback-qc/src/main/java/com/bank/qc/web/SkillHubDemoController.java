package com.bank.qc.web;

import com.bank.agent.governance.eval.EvalArtifactStore;
import com.bank.agent.governance.eval.GateResult;
import com.bank.agent.governance.skill.SkillRegistry;
import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.agent.governance.skill.SkillVersion;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.eval.SkillHubSeeder;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 技能中心演示端：查看生效版本、发布候选版本（绑定评测门禁）、灰度/转正/回滚。
 *
 * <p>发布候选版本复用阶段二的门禁结论：只有 gateReportId 对应的门禁结果 passed=true，
 * 才允许发布灰度版本，形成"评测 → 门禁 → 灰度 → 转正/回滚"的完整闭环。
 */
@RestController
@RequestMapping("/api/skills")
public class SkillHubDemoController {

    private final SkillRegistry registry;
    private final EvalArtifactStore evalStore;

    public SkillHubDemoController(SkillRegistry registry, EvalArtifactStore evalStore) {
        this.registry = registry;
        this.evalStore = evalStore;
    }

    /** 当前各租户生效版本 + 全部版本历史。 */
    @GetMapping("/dashboard")
    public Map<String, Object> dashboard() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skillId", SkillHubSeeder.SKILL_ID);
        out.put("activeForBankA", registry.effective(SkillHubSeeder.SKILL_ID, "bank-a"));
        out.put("activeForBankB", registry.effective(SkillHubSeeder.SKILL_ID, "bank-b"));
        out.put("versions", registry.historyView(SkillHubSeeder.SKILL_ID));
        return out;
    }

    /** 查看可用的门禁结论（供选择 gateReportId）。 */
    @GetMapping("/gates")
    public List<GateResult> gates() {
        return evalStore.listGateResults();
    }

    /**
     * 发布候选版本：基于内置默认规则做增量修改（新增禁用话术 / 收紧必检项），
     * 必须绑定一个 passed=true 的门禁结论（阶段二产出）。
     */
    @PostMapping("/publish-candidate")
    public ResponseEntity<?> publishCandidate(@RequestBody CandidateRequest req) {
        GateResult gate = req.gateIndex() >= 0
                ? evalStore.listGateResults().stream()
                        .filter(g -> g.passed()).toList().stream()
                        .skip(req.gateIndex()).findFirst().orElse(null)
                : evalStore.listGateResults().stream()
                        .filter(g -> g.candidateReportId() != null
                                && g.candidateReportId().equals(req.gateReportId()))
                        .findFirst().orElse(null);

        if (gate == null || !gate.passed()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "未找到通过的门禁结论，请先完成阶段二评测门禁对比",
                    "hint", "调用 /agent/governance/eval/gate 产出 passed=true 的门禁结果"));
        }

        SkillRuleSpec base = QcRuleEngine.defaultSpec();
        Map<String, List<String>> mandatory = new LinkedHashMap<>(base.mandatory());
        Map<String, String> forbidden = new LinkedHashMap<>(base.forbidden());
        if (req.addForbidden() != null && !req.addForbidden().isBlank()) {
            forbidden.putIfAbsent(req.addForbidden(), req.addForbiddenReason() == null
                    ? "候选版本新增禁用话术" : req.addForbiddenReason());
        }
        if (req.removeMandatory() != null && !req.removeMandatory().isBlank()) {
            mandatory.remove(req.removeMandatory());
        }
        SkillRuleSpec candidate = new SkillRuleSpec(mandatory, forbidden, base.promptTemplate(),
                req.description() == null ? "候选版本" : req.description());

        try {
            SkillVersion v = registry.publish(
                    SkillHubSeeder.SKILL_ID, candidate, req.grayTenants(),
                    gate.candidateReportId(), true, req.publishedBy() == null
                            ? "demo-admin" : req.publishedBy());
            return ResponseEntity.ok(Map.of("skillId", v.skillId(), "version", v.version(),
                    "status", v.status().name(), "gateReportId", gate.candidateReportId()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/{version}/promote")
    public ResponseEntity<?> promote(@PathVariable String version) {
        try {
            SkillVersion v = registry.promote(SkillHubSeeder.SKILL_ID, version);
            return ResponseEntity.ok(Map.of("version", v.version(), "status", v.status().name()));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/rollback")
    public ResponseEntity<?> rollback() {
        try {
            SkillVersion v = registry.rollback(SkillHubSeeder.SKILL_ID);
            return ResponseEntity.ok(Map.of("version", v.version(), "rolledBack", true));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    public record CandidateRequest(
            List<String> grayTenants,
            String addForbidden,
            String addForbiddenReason,
            String removeMandatory,
            String description,
            String publishedBy,
            String gateReportId,
            int gateIndex) {}
}
