package com.bank.agent.governance.intent;

import com.bank.agent.governance.common.RiskLevel;
import com.bank.agent.governance.config.ConfigVersionRegistry;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.observability.LayerType;
import com.bank.agent.governance.observability.MetricsRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * 意图路由：rewrite → NER → 意图树（最长模式命中）→ LLM 自主规划兜底。
 * 意图树内容来自 ConfigVersionRegistry，配置发布后自动生效，无需重启。
 *
 * <p>在真实路由入口埋 intent 层指标：route.count/duration（带 decision 结果）、
 * decision.count（matched/llm-planned/unmatched）、unmatched 记 blocked.count。
 * 未走到的分支不记，保证指标与真实调用一致。</p>
 */
public class IntentRouter {

    private static final Logger log = LoggerFactory.getLogger(IntentRouter.class);

    private final ConfigVersionRegistry registry;
    private final ObjectMapper yamlMapper;
    private final ObjectProvider<NerExtractor> nerProvider;
    private final ObjectProvider<QueryRewriter> rewriterProvider;
    private final ObjectProvider<LlmPlanner> plannerProvider;
    private final MetricsRegistry metrics;
    private final AtomicReference<ParsedTree> cache = new AtomicReference<>();

    public IntentRouter(ConfigVersionRegistry registry,
                        ObjectProvider<NerExtractor> nerProvider,
                        ObjectProvider<QueryRewriter> rewriterProvider,
                        ObjectProvider<LlmPlanner> plannerProvider) {
        this(registry, nerProvider, rewriterProvider, plannerProvider, null);
    }

    public IntentRouter(ConfigVersionRegistry registry,
                        ObjectProvider<NerExtractor> nerProvider,
                        ObjectProvider<QueryRewriter> rewriterProvider,
                        ObjectProvider<LlmPlanner> plannerProvider,
                        MetricsRegistry metrics) {
        this.registry = registry;
        this.yamlMapper = new ObjectMapper(new YAMLFactory());
        this.nerProvider = nerProvider;
        this.rewriterProvider = rewriterProvider;
        this.plannerProvider = plannerProvider;
        this.metrics = metrics;
    }

    public IntentRoute route(String query) {
        long start = System.nanoTime();
        String scenario = scenario();
        String normalized = query == null ? "" : query.trim();
        QueryRewriter rewriter = rewriterProvider.getIfAvailable();
        if (rewriter != null) {
            try {
                normalized = rewriter.rewrite(normalized);
            } catch (Exception e) {
                log.warn("问题改写失败，使用原问题", e);
            }
        }

        Map<String, String> entities = new LinkedHashMap<>();
        NerExtractor ner = nerProvider.getIfAvailable();
        if (ner != null) {
            try {
                entities.putAll(ner.extract(normalized));
            } catch (Exception e) {
                log.warn("NER 抽取失败", e);
            }
        }

        ParsedTree tree = tree();
        IntentDefinition best = null;
        String bestPattern = null;
        for (IntentDefinition candidate : tree.intents()) {
            for (String pattern : candidate.getPatterns()) {
                if (pattern != null && !pattern.isBlank() && normalized.contains(pattern)) {
                    if (best == null || pattern.length() > bestPattern.length()) {
                        best = candidate;
                        bestPattern = pattern;
                    }
                }
            }
        }

        if (best != null) {
            AgentContextHolder.putIntent(best.getId());
            finish(start, scenario, "matched", true, null);
            return new IntentRoute(best, normalized, bestPattern, entities,
                    "rewrite -> ner -> intent-tree[" + best.getId() + " via " + bestPattern + "]", false);
        }

        LlmPlanner planner = plannerProvider.getIfAvailable();
        if (planner != null) {
            try {
                String skill = planner.plan(normalized, tree.skills());
                if (skill != null) {
                    IntentDefinition synthetic = new IntentDefinition();
                    synthetic.setId("llm-planned");
                    synthetic.setDescription("LLM 基于 SKILL.md 自主规划");
                    synthetic.setSkill(skill);
                    synthetic.setRisk(RiskLevel.MEDIUM);
                    synthetic.setHitl(false);
                    AgentContextHolder.putIntent(synthetic.getId());
                    finish(start, scenario, "llm-planned", true, null);
                    return new IntentRoute(synthetic, normalized, null, entities,
                            "rewrite -> ner -> intent-tree(miss) -> llm-plan[" + skill + "]", true);
                }
            } catch (Exception e) {
                log.warn("LLM 规划失败", e);
            }
        }

        AgentContextHolder.putIntent("unmatched");
        finish(start, scenario, "unmatched", false, "unmatched");
        return IntentRoute.unmatched(normalized, entities);
    }

    /** 记录一次路由的终态指标。reason 非 null 时同时记 blocked。 */
    private void finish(long start, String scenario, String decision, boolean success, String reason) {
        if (metrics == null) {
            return;
        }
        long latencyMs = (System.nanoTime() - start) / 1_000_000;
        metrics.record(LayerType.INTENT, "route", scenario, latencyMs, success, null);
        metrics.recordDecision(LayerType.INTENT, decision, scenario, success);
        if (reason != null) {
            metrics.recordBlocked(LayerType.INTENT, reason, scenario);
        }
    }

    private static String scenario() {
        AgentContext ctx = AgentContextHolder.get();
        return ctx == null ? null : ctx.scenario();
    }

    /** 当前意图树声明的全部技能，供权限过滤与 LLM 规划使用。 */
    public Set<String> declaredSkills() {
        return tree().skills();
    }

    private ParsedTree tree() {
        ConfigVersionRegistry.ConfigSnapshot snapshot = registry.current();
        ParsedTree cached = cache.get();
        if (cached != null && cached.version() == snapshot.version()) {
            return cached;
        }
        List<IntentDefinition> intents;
        try {
            String yaml = snapshot.entries().getOrDefault(
                    ConfigVersionRegistry.KEY_INTENT_TREE, "intents: []");
            IntentTreeDocument doc = yamlMapper.readValue(yaml, IntentTreeDocument.class);
            intents = doc.getIntents() == null ? List.of() : doc.getIntents();
        } catch (Exception e) {
            log.error("意图树解析失败，使用空树并保留旧版本行为", e);
            intents = cached == null ? List.of() : cached.intents();
        }
        Set<String> skills = intents.stream()
                .map(IntentDefinition::getSkill)
                .filter(s -> s != null && !s.isBlank())
                .collect(Collectors.toUnmodifiableSet());
        ParsedTree parsed = new ParsedTree(snapshot.version(), List.copyOf(intents), skills);
        cache.set(parsed);
        return parsed;
    }

    private record ParsedTree(long version, List<IntentDefinition> intents, Set<String> skills) {}
}
