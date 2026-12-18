package com.bank.qc;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.eval.*;
import com.bank.agent.governance.skill.*;
import com.bank.qc.engine.QcRuleCatalog;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.engine.ResponseClassifier;
import com.bank.qc.eval.SkillHubSeeder;
import com.bank.qc.pipeline.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 4：抽样复核 → 门禁 → 灰度 → 转正 → 回滚演练与验收。 */
class RolloutDrillTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final CaseBundleLoader loader = new CaseBundleLoader(mapper);
    private final TranscriptNormalizer normalizer = new TranscriptNormalizer();
    private final CaseBindingGate bindingGate = new CaseBindingGate();
    private final QcRuleCatalog catalog = new QcRuleCatalog(mapper);
    private final ResponseClassifier classifier = new ResponseClassifier(mapper);
    private final QcRuleEngine engine = new QcRuleEngine(catalog, classifier);
    private final QuestionUnitBuilder unitBuilder = new QuestionUnitBuilder(
            new QuestionTemplateRenderer(), new QuestionAligner(), classifier, loader);
    private final RuleJudgeMetadata metadata = new RuleJudgeMetadata(mapper);
    private final L4bSystemDataChecker l4b = new L4bSystemDataChecker(loader, metadata);
    private final SemanticAligner l4c = new RuleBasedSemanticAligner();
    private final EngineInspector inspector =
            new EngineInspector(engine, catalog, classifier, normalizer, bindingGate, loader);
    private final QcPipeline pipeline = new QcPipeline(normalizer, bindingGate, loader,
            unitBuilder, engine, l4b, l4c, inspector, new DiffAttributor(),
            new PipelineEvalGate(), metadata);

    private static class MemorySkillStore implements SkillArtifactStore {
        final Map<String, SkillVersion> data = new LinkedHashMap<>();
        private static String key(String s, String v) { return s + "/" + v; }
        @Override public void save(SkillVersion v) { data.put(key(v.skillId(), v.version()), v); }
        @Override public void updateStatus(String s, String v, SkillVersion.Status st) {
            SkillVersion old = data.get(key(s, v));
            if (old != null) data.put(key(s, v), new SkillVersion(old.skillId(), old.version(), old.spec(),
                    st, old.grayTenants(), old.gateReportId(), old.gatePassed(),
                    old.publishedBy(), old.createdAt()));
        }
        @Override public Optional<SkillVersion> find(String s, String v) { return Optional.ofNullable(data.get(key(s, v))); }
        @Override public List<SkillVersion> list(String s) {
            return data.values().stream().filter(v -> v.skillId().equals(s)).toList();
        }
        @Override public List<SkillVersion> listAll() { return List.copyOf(data.values()); }
    }

    private static class MemoryEvalStore implements EvalArtifactStore {
        final List<EvalSet> sets = new ArrayList<>();
        @Override public void saveSet(EvalSet s) { sets.add(s); }
        @Override public Optional<EvalSet> findSet(String n, String v) {
            return sets.stream().filter(s -> s.getName().equals(n) && s.getVersion().equals(v)).findFirst();
        }
        @Override public List<EvalSet> listSets() { return sets; }
        @Override public void saveReport(EvalReport r) {}
        @Override public Optional<EvalReport> findReport(String id) { return Optional.empty(); }
        @Override public List<EvalReport> listReports() { return List.of(); }
        @Override public void saveGateResult(GateResult r) {}
        @Override public List<GateResult> listGateResults() { return List.of(); }
    }

    private RolloutDrillService drillService(SkillRegistry registry, MemoryEvalStore evalStore) {
        return new RolloutDrillService(pipeline, registry,
                new RegressionCaseGenerator(evalStore), loader);
    }

    @Test
    @SuppressWarnings("unchecked")
    void dryRunPassesSamplingGateAndGeneratesRegressionSet() {
        MemorySkillStore store = new MemorySkillStore();
        GovernanceProperties.SkillHub props = new GovernanceProperties.SkillHub();
        props.setRefreshEnabled(false);
        SkillRegistry registry = new SkillRegistry(store, null, null, mapper, props);
        registry.reload();
        MemoryEvalStore evalStore = new MemoryEvalStore();

        Map<String, Object> r = drillService(registry, evalStore).drill(false);
        assertEquals(true, r.get("gatePassed"), String.valueOf(r.get("samples")));
        assertEquals(1.0, (Double) r.get("accuracy"));
        List<Map<String, Object>> samples = (List<Map<String, Object>>) r.get("samples");
        assertEquals(3, samples.size());
        assertEquals("CASE_MISMATCH", samples.get(0).get("actual"), "真实文本必须 fail-closed");
        assertEquals("MANUAL_REVIEW", samples.get(1).get("actual"));
        assertEquals("FAIL", samples.get(2).get("actual"));
        assertTrue(samples.stream().allMatch(s -> Boolean.TRUE.equals(s.get("gatePassed"))));
        Map<String, Object> regression = (Map<String, Object>) r.get("regressionSet");
        assertTrue((Integer) regression.get("cases") >= 6);
        assertNotNull(regression.get("fingerprint"));
        Map<String, Object> rollout = (Map<String, Object>) r.get("rollout");
        assertEquals("DRY_RUN_OK", rollout.get("decision"));
        assertTrue(store.listAll().isEmpty(), "推演不得改变技能版本");
    }

    @Test
    void applyRunsGrayPromoteRollbackAndRestoresVersion() {
        MemorySkillStore store = new MemorySkillStore();
        GovernanceProperties.SkillHub props = new GovernanceProperties.SkillHub();
        props.setRefreshEnabled(false);
        SkillRegistry registry = new SkillRegistry(store, null, null, mapper, props);
        // 基线 ACTIVE v1
        registry.bootstrap(SkillHubSeeder.SKILL_ID, QcRuleEngine.defaultSpec(), "drill-test");
        String before = registry.resolve(SkillHubSeeder.SKILL_ID, null).orElseThrow().version();
        Map<String, Object> r = drillService(registry, new MemoryEvalStore()).drill(true);
        assertEquals(true, r.get("gatePassed"));
        Map<String, Object> rollout = (Map<String, Object>) r.get("rollout");
        assertEquals("ROLLBACK_VERIFIED", rollout.get("decision"), String.valueOf(rollout));
        assertNotNull(rollout.get("grayVersion"));
        assertNotNull(rollout.get("promotedVersion"));
        assertNotNull(rollout.get("rollbackVersion"));
        assertEquals(before, rollout.get("versionAfter"), "回滚后必须恢复原生效版本");
        assertEquals(true, rollout.get("restored"));
    }
}
