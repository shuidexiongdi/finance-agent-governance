package com.bank.qc.pipeline;

import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.skill.SkillRegistry;
import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.agent.governance.skill.SkillVersion;
import com.bank.qc.engine.QcRuleEngine;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 阶段 3：对照式判定管线入口，复用 SkillsHub 生效规则版本。 */
@RestController
@RequestMapping("/api/qc/pipeline")
public class PipelineController {

    private static final String SKILL = "qc.contract_review";
    private final QcPipeline pipeline;
    private final SkillRegistry skillRegistry;
    private final RuleJudgeMetadata metadata;
    private final CaseBundleLoader loader;
    private final CaseBundleRegistry registry;

    public PipelineController(QcPipeline pipeline, SkillRegistry skillRegistry,
                              RuleJudgeMetadata metadata, CaseBundleLoader loader,
                              CaseBundleRegistry registry) {
        this.pipeline = pipeline;
        this.skillRegistry = skillRegistry;
        this.metadata = metadata;
        this.loader = loader;
        this.registry = registry;
    }

    public record PipelineRequest(String transcript, String baselineVerdict, List<String> baselineHits,
                                  String mode, String caseId) {}

    @PostMapping("/inspect")
    public Map<String, Object> inspect(@RequestBody PipelineRequest req) {
        QcPipeline.PipelineOutcome outcome = pipeline.run(
                req.transcript() == null ? "" : req.transcript(), activeSpec(),
                req.baselineVerdict(), req.baselineHits(), req.mode(), req.caseId());
        return outcome.snapshot();
    }

    /** 已注册案例包目录：前端据此选择 caseId，解除单案例硬编码。 */
    @GetMapping("/cases")
    public Map<String, Object> cases() {
        return Map.of("count", registry.size(), "cases", registry.catalog());
    }

    @GetMapping("/metadata")
    public Map<String, Object> metadata() {
        Map<String, Object> m = new LinkedHashMap<>(metadata.snapshot());
        m.put("caseId", loader.get().caseId);
        m.put("bundleFingerprint", loader.get().fingerprint());
        m.put("dataGaps", loader.get().dataGaps);
        return m;
    }

    private SkillRuleSpec activeSpec() {
        AgentContext ctx = AgentContextHolder.get();
        String tenant = ctx == null ? null : ctx.tenantId();
        return skillRegistry.resolve(SKILL, tenant).map(SkillVersion::spec)
                .orElseGet(QcRuleEngine::defaultSpec);
    }
}
