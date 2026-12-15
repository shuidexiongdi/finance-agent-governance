package com.bank.agent.governance.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * 六层业务指标注册器。无 MeterRegistry Bean 时自动降级为 SimpleMeterRegistry，
 * 保证 Starter 在没有 actuator 的场景也能启动。
 *
 * <p>指标分层命名：{@code <prefix>.<layer>.<event>.<suffix>}，layer 取 LayerType.tag()。
 * 当前业务侧埋点集中在 execution 层，其余五层（access/presentation/intent/tool/knowledge）
 * 通过本类提供的通用方法即可按同一模式接入。</p>
 */
public class MetricsRegistry {

    private final MeterRegistry registry;
    private final String prefix;
    private final boolean enabled;
    private final Map<String, LongAdder> activeGauges = new ConcurrentHashMap<>();

    public MetricsRegistry(ObjectProvider<MeterRegistry> registryProvider, String prefix, boolean enabled) {
        this.registry = registryProvider == null
                ? new SimpleMeterRegistry()
                : registryProvider.getIfAvailable(SimpleMeterRegistry::new);
        this.prefix = prefix == null || prefix.isBlank() ? "agent.governance" : prefix;
        this.enabled = enabled;
    }

    /**
     * 通用分阶段耗时记录（六层共用）。
     *
     * @param layer    层级
     * @param stage    阶段名（如 INPUT_SECURITY / LLM / TOOL）
     * @param scenario 场景
     * @param latencyMs 耗时毫秒
     * @param success  是否成功
     */
    public void recordStage(LayerType layer, String stage, String scenario, long latencyMs, boolean success) {
        if (!enabled) {
            return;
        }
        Tags tags = Tags.of(
                "layer", layer.tag(),
                "stage", sanitize(stage),
                "scenario", scenario == null ? "none" : sanitize(scenario),
                "outcome", success ? "success" : "failure");
        counter(layer, "stage", "count", tags).increment();
        timer(layer, "stage", "duration", tags).record(Duration.ofMillis(Math.max(0, latencyMs)));
    }

    /** 拦截/阻断计数，带 reason 标签。 */
    public void recordBlocked(LayerType layer, String reason, String scenario) {
        if (!enabled) {
            return;
        }
        Tags tags = Tags.of(
                "layer", layer.tag(),
                "scenario", scenario == null ? "none" : sanitize(scenario),
                "reason", sanitize(reason));
        counter(layer, "blocked", "count", tags).increment();
    }

    /** 决策结果计数，带 decision 与 outcome 标签。 */
    public void recordDecision(LayerType layer, String decision, String scenario, boolean success) {
        if (!enabled) {
            return;
        }
        Tags tags = Tags.of(
                "layer", layer.tag(),
                "scenario", scenario == null ? "none" : sanitize(scenario),
                "decision", sanitize(decision),
                "outcome", success ? "success" : "failure");
        counter(layer, "decision", "count", tags).increment();
    }

    public void record(LayerType layer, String event, String scenario, long latencyMs,
                       boolean success, Map<String, Object> extra) {
        if (!enabled) {
            return;
        }
        Tags tags = Tags.of(
                "layer", layer.tag(),
                "event", sanitize(event),
                "scenario", scenario == null ? "none" : sanitize(scenario),
                "outcome", success ? "success" : "failure");
        counter(layer, event, "count", tags).increment();
        timer(layer, event, "duration", tags).record(Duration.ofMillis(Math.max(0, latencyMs)));
        if (extra != null && !extra.isEmpty()) {
            Tags errorTags = Tags.of("layer", layer.tag(), "event", sanitize(event),
                    "code", String.valueOf(extra.getOrDefault("errorCode", "unknown")));
            counter(layer, event, "error.count", errorTags).increment();
        }
    }

    /** 活跃请求数：+1/-1 配对调用。 */
    public void active(LayerType layer, String event, int delta) {
        if (!enabled) {
            return;
        }
        String key = layer.tag() + "." + sanitize(event) + ".active";
        LongAdder adder = activeGauges.computeIfAbsent(key, k -> {
            LongAdder a = new LongAdder();
            registry.gauge(prefix + "." + k, Tags.of("layer", layer.tag()), a, LongAdder::doubleValue);
            return a;
        });
        if (delta >= 0) {
            adder.increment();
        } else {
            adder.decrement();
        }
    }

    public MeterRegistry delegate() {
        return registry;
    }

    private Counter counter(LayerType layer, String event, String suffix, Tags tags) {
        return registry.counter(prefix + "." + layer.tag() + "." + sanitize(event) + "." + suffix, tags);
    }

    private Timer timer(LayerType layer, String event, String suffix, Tags tags) {
        return registry.timer(prefix + "." + layer.tag() + "." + sanitize(event) + "." + suffix, tags);
    }

    private static String sanitize(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", ".");
    }
}
