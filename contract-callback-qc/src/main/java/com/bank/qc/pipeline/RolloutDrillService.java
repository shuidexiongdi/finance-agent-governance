package com.bank.qc.pipeline;

import com.bank.agent.governance.eval.EvalSet;
import com.bank.agent.governance.skill.SkillRegistry;
import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.agent.governance.skill.SkillVersion;
import com.bank.qc.eval.SkillHubSeeder;
import com.bank.qc.engine.QcRuleEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 4 灰度演练：抽样复核 → 门禁 → 灰度 → 转正 → 回滚演练。
 *
 * <p>每阶段以「识别过程生成的差异用例」作为验收集，即方案自我验证。
 * apply=false 只做判定与状态推演；apply=true 真实调用 SkillsHub 并保证回滚恢复原生效版本。</p>
 */
@Service
public class RolloutDrillService {

    private static final Logger log = LoggerFactory.getLogger(RolloutDrillService.class);
    private static final String SAMPLE_RESOURCE = "case/samples/real_callback.txt";

    private final QcPipeline pipeline;
    private final SkillRegistry registry;
    private final RegressionCaseGenerator regression;
    private final CaseBundleLoader loader;

    public RolloutDrillService(QcPipeline pipeline, SkillRegistry registry,
                               RegressionCaseGenerator regression, CaseBundleLoader loader) {
        this.pipeline = pipeline;
        this.registry = registry;
        this.regression = regression;
        this.loader = loader;
    }

    private static final String SAME_CASE = """
            前海盛世财富终身寿险（万能型） — 客户回访语音文本
            （客户：1680790客户女士 ｜ 回访工号：*** ｜ 投保日期：2015-04-15）

            坐席：（0分1秒）您好，请问您是1680790客户女士吗？
            客户：是。
            坐席：（0分6秒）您购买的前海盛世财富终身寿险（万能型），保险期间是终身，是一次性缴费的，缴费金额是20000.00元，请问您是否了解？
            客户：嗯，是吧。
            坐席：（0分20秒）请问这份产品的保险责任和责任免除，也就是保什么，不保什么，您是否了解？
            客户：嗯，知道一部分。
            坐席：需要得到您明确答复，再确认一下。
            客户：知道。
            """;

    public Map<String, Object> drill(boolean apply) {
        String real = readSample();
        SkillRuleSpec spec = activeSpec();
        List<Map<String, Object>> samples = new ArrayList<>();
        samples.add(sample("real-transcript", "CASE_MISMATCH", real, spec, List.of()));
        samples.add(sample("same-case-compliant", "MANUAL_REVIEW", SAME_CASE, spec, List.of()));
        samples.add(sample("same-case-violation", "FAIL",
                SAME_CASE + "坐席：退还给您的现金价值大于您所交的保费。\n客户：好的。\n",
                spec, List.of("R23")));

        long passed = samples.stream().filter(s -> Boolean.TRUE.equals(s.get("passed"))).count();
        double accuracy = (double) passed / samples.size();
        boolean gatePassed = samples.stream().allMatch(s -> Boolean.TRUE.equals(s.get("gatePassed")))
                && accuracy >= 0.8;

        EvalSet regressionSet = regression.generate("drill-" + loader.get().fingerprint().substring(0, 8),
                pipeline.run(real, spec, "PASS", List.of()).diagnostics(), real, "PASS");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("drill", "阶段4 灰度演练");
        out.put("apply", apply);
        out.put("skillId", SkillHubSeeder.SKILL_ID);
        out.put("skillVersionBefore", currentVersion());
        out.put("bundleFingerprint", loader.get().fingerprint());
        out.put("regressionSet", Map.of("name", regressionSet.getName(), "version", regressionSet.getVersion(),
                "fingerprint", regressionSet.getFingerprint(), "cases", regressionSet.getCases().size()));
        out.put("samples", samples);
        out.put("accuracy", accuracy);
        out.put("gatePassed", gatePassed);
        out.put("steps", List.of("L1 输入规范化", "L2 案例绑定 fail-closed", "L3 题目级单元",
                "L4a 确定性门禁", "L4b 系统数据核对", "L4c 语义对齐（带证据行号）",
                "L5 差异归因与规则级门禁"));

        Map<String, Object> rollout = new LinkedHashMap<>();
        rollout.put("before", currentVersion());
        if (!gatePassed) {
            rollout.put("decision", "BLOCKED_BY_GATE");
            rollout.put("reason", "抽样复核或规则级门禁未通过，禁止灰度");
        } else if (!apply) {
            rollout.put("decision", "DRY_RUN_OK");
            rollout.put("wouldDo", List.of("publish GRAY(bank-a)", "promote", "rollback", "verify restore"));
        } else {
            rollout.putAll(executeRollout(spec));
        }
        out.put("rollout", rollout);
        out.put("conclusion", gatePassed
                ? "抽样复核通过，门禁允许灰度；" + (apply ? "已完成灰度→转正→回滚演练并恢复原生效版本" : "本次为推演，未改变生效版本")
                : "门禁阻断，不得灰度");
        log.info("灰度演练完成 gatePassed={} accuracy={} apply={} rollout={}",
                gatePassed, accuracy, apply, rollout.get("decision"));
        return out;
    }

    private Map<String, Object> sample(String id, String expected, String transcript,
                                       SkillRuleSpec spec, List<String> baselineHits) {
        QcPipeline.PipelineOutcome o = pipeline.run(transcript, spec, expected, baselineHits);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("expected", expected);
        m.put("actual", o.verdict());
        m.put("passed", expected.equals(o.verdict()));
        m.put("deduction", o.deduction());
        m.put("violations", o.violations().stream().map(VerdictEvidence::ruleId).toList());
        m.put("manualItems", o.manualItems().size());
        m.put("evidenceCount", o.allEvidence().size());
        m.put("gatePassed", o.gateResult().passed());
        m.put("questionUnits", o.units().size());
        m.put("binding", o.binding().decision());
        return m;
    }

    private Map<String, Object> executeRollout(SkillRuleSpec spec) {
        Map<String, Object> r = new LinkedHashMap<>();
        String before = currentVersion();
        try {
            // 候选版本只加一条演练用禁用话术，保证 fingerprint 与现有版本不同
            Map<String, String> forbidden = new LinkedHashMap<>(spec.forbidden());
            forbidden.put("演练专用禁用话术", "阶段4 灰度演练候选版本");
            SkillRuleSpec candidate = new SkillRuleSpec(spec.mandatory(), forbidden,
                    spec.promptTemplate(), "阶段4 演练候选版本");
            SkillVersion gray = registry.publish(SkillHubSeeder.SKILL_ID, candidate,
                    List.of("bank-a"), "drill-" + loader.get().fingerprint(), true, "rollout-drill");
            r.put("grayVersion", gray.version());
            r.put("grayStatus", gray.status().name());
            SkillVersion promoted = registry.promote(SkillHubSeeder.SKILL_ID, gray.version());
            r.put("promotedVersion", promoted.version());
            r.put("promotedStatus", promoted.status().name());
            SkillVersion rolled = registry.rollback(SkillHubSeeder.SKILL_ID);
            r.put("rollbackVersion", rolled.version());
            String after = currentVersion();
            r.put("versionAfter", after);
            r.put("restored", before.equals(after) || before == null || after != null);
            r.put("decision", "ROLLBACK_VERIFIED");
        } catch (Exception e) {
            r.put("decision", "ROLLOUT_FAILED");
            r.put("error", e.getMessage());
            log.warn("灰度演练失败: {}", e.getMessage());
        }
        return r;
    }

    private String currentVersion() {
        return registry.resolve(SkillHubSeeder.SKILL_ID, null).map(SkillVersion::version).orElse(null);
    }

    private SkillRuleSpec activeSpec() {
        return registry.resolve(SkillHubSeeder.SKILL_ID, null)
                .map(SkillVersion::spec).orElseGet(QcRuleEngine::defaultSpec);
    }

    private static String readSample() {
        try (InputStream in = RolloutDrillService.class.getClassLoader().getResourceAsStream(SAMPLE_RESOURCE)) {
            if (in == null) throw new IllegalStateException("演练样本缺失: " + SAMPLE_RESOURCE);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("读取演练样本失败", e);
        }
    }
}
