package com.bank.agent.governance.skill;

import com.bank.agent.governance.config.GovernanceProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * 技能版本注册表（SkillsHub 核心）。
 *
 * <p>能力：
 * <ul>
 *   <li>发布：新版本落库 + 内存快照原子切换 + Redis Pub/Sub 通知其它 Pod 刷新；</li>
 *   <li>灰度：版本可指定 grayTenants，仅名单内租户生效；未命中者继续用稳定版；</li>
 *   <li>转正：灰度验证通过后 promote 为全量 ACTIVE，旧版本归档；</li>
 *   <li>回滚：一键回到上一个 ACTIVE 版本（作为新版本发布，保证各 Pod 一致）；</li>
 *   <li>门禁联动：发布时可要求绑定评测门禁报告且 gatePassed=true，否则拒绝。</li>
 * </ul>
 *
 * <p>每个 Pod 持有一份不可变快照 {@code Map<skillId, List<SkillVersion>>}，按 tenantId 解析生效版本：
 * 优先匹配 GRAY 且命中白名单的版本，否则用 ACTIVE。快照通过 AtomicReference 原子替换，读路径无锁。
 */
public class SkillRegistry implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(SkillRegistry.class);

    private final SkillArtifactStore store;
    private final StringRedisTemplate redis;
    private final RedisMessageListenerContainer container;
    private final ObjectMapper objectMapper;
    private final GovernanceProperties.SkillHub props;
    private final String channel;
    private final boolean requireGate;

    /** skillId -> 版本列表（按版本号降序）。整体不可变，原子替换。 */
    private final java.util.concurrent.atomic.AtomicReference<Map<String, List<SkillVersion>>> snapshot =
            new java.util.concurrent.atomic.AtomicReference<>(Map.of());

    public SkillRegistry(SkillArtifactStore store, StringRedisTemplate redis,
                         RedisMessageListenerContainer container, ObjectMapper objectMapper,
                         GovernanceProperties.SkillHub props) {
        this.store = store;
        this.redis = redis;
        this.container = container;
        this.objectMapper = objectMapper;
        this.props = props;
        this.channel = props.getTopic();
        this.requireGate = props.isRequireGate();
    }

    @PostConstruct
    public void start() {
        reload();
        if (props.isRefreshEnabled()) {
            container.addMessageListener(this, ChannelTopic.of(channel));
            log.info("SkillsHub 已订阅热更新 topic={} requireGate={}", channel, requireGate);
        }
    }

    /** 从存储重载全部版本，构建新快照并原子替换。 */
    public final void reload() {
        Map<String, List<SkillVersion>> grouped = store.listAll().stream()
                .sorted(Comparator.comparingInt((SkillVersion v) -> versionNumber(v.version())).reversed())
                .collect(Collectors.groupingBy(
                        SkillVersion::skillId,
                        LinkedHashMap::new,
                        Collectors.toCollection(ArrayList::new)));
        Map<String, List<SkillVersion>> immutable = new LinkedHashMap<>();
        grouped.forEach((k, v) -> immutable.put(k, List.copyOf(v)));
        snapshot.set(Map.copyOf(immutable));
        log.info("SkillsHub 快照已加载 skills={} versions={}", immutable.size(),
                immutable.values().stream().mapToInt(List::size).sum());
    }

    /** 按租户解析生效版本：GRAY 命中优先，否则 ACTIVE。 */
    public Optional<SkillVersion> resolve(String skillId, String tenantId) {
        List<SkillVersion> versions = snapshot.get().get(skillId);
        if (versions == null) return Optional.empty();
        for (SkillVersion v : versions) {
            if (v.status() == SkillVersion.Status.GRAY
                    && tenantId != null && v.grayTenants().contains(tenantId)) {
                return Optional.of(v);
            }
        }
        return versions.stream()
                .filter(v -> v.status() == SkillVersion.Status.ACTIVE)
                .findFirst();
    }

    /** 解析生效规则内容；未发布任何版本时返回 empty，由调用方决定是否用内置默认。 */
    public Optional<SkillRuleSpec> resolveSpec(String skillId, String tenantId) {
        return resolve(skillId, tenantId).map(SkillVersion::spec);
    }

    /** 当前生效版本元信息（不含 spec 详情，供管理页展示）。 */
    public Map<String, Object> effective(String skillId, String tenantId) {
        Optional<SkillVersion> v = resolve(skillId, tenantId);
        if (v.isEmpty()) return Map.of("skillId", skillId, "version", "NONE");
        SkillVersion s = v.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skillId", s.skillId());
        out.put("version", s.version());
        out.put("status", s.status().name());
        out.put("grayTenants", s.grayTenants());
        out.put("gatePassed", s.gatePassed());
        out.put("gateReportId", s.gateReportId());
        out.put("publishedBy", s.publishedBy());
        out.put("createdAt", s.createdAt().toString());
        return out;
    }

    /**
     * 发布新版本。content 相同（fingerprint 一致）时复用当前版本号，避免重复发布。
     *
     * @param grayTenants 为空表示全量发布（直接成为新 ACTIVE）；非空表示灰度发布。
     * @param gateReportId 门禁报告 id；requireGate=true 时必须提供且门禁通过。
     */
    public SkillVersion publish(String skillId, SkillRuleSpec spec, List<String> grayTenants,
                                String gateReportId, boolean gatePassed, String publishedBy) {
        if (requireGate && (!gatePassed || gateReportId == null || gateReportId.isBlank())) {
            throw new IllegalStateException("技能发布被门禁阻断：需提供 gateReportId 且门禁通过");
        }
        List<SkillVersion> current = snapshot.get().getOrDefault(skillId, List.of());
        Optional<SkillVersion> duplicate = current.stream()
                .filter(v -> v.spec().fingerprint().equals(spec.fingerprint())
                        && v.status() != SkillVersion.Status.ARCHIVED)
                .findFirst();
        if (duplicate.isPresent()) {
            log.info("技能内容与现有版本一致，跳过重复发布 skill={} version={}", skillId, duplicate.get().version());
            return duplicate.get();
        }

        int next = 1;
        for (SkillVersion v : current) {
            next = Math.max(next, versionNumber(v.version()) + 1);
        }
        String version = "v" + next;
        SkillVersion.Status status = grayTenants == null || grayTenants.isEmpty()
                ? SkillVersion.Status.ACTIVE : SkillVersion.Status.GRAY;
        SkillVersion fresh = new SkillVersion(skillId, version, spec, status, grayTenants,
                gateReportId, gatePassed, publishedBy, Instant.now());

        store.save(fresh);
        // 全量发布：旧 ACTIVE 归档（灰度发布不动稳定版）
        if (status == SkillVersion.Status.ACTIVE) {
            current.stream()
                    .filter(v -> v.status() == SkillVersion.Status.ACTIVE)
                    .forEach(v -> store.updateStatus(skillId, v.version(), SkillVersion.Status.ARCHIVED));
        }
        reload();
        broadcast(skillId, version, status.name());
        log.info("技能版本已发布 skill={} version={} status={} gray={} gate={}",
                skillId, version, status, grayTenants, gateReportId);
        return fresh;
    }

    /**
     * 初始化基线：仅当该技能尚无任何版本时，写入 ACTIVE v1。
     * 基线建立不属于"变更发布"，故不受门禁约束；已有版本时幂等返回现有 ACTIVE。
     */
    public SkillVersion bootstrap(String skillId, SkillRuleSpec spec, String publishedBy) {
        if (!store.list(skillId).isEmpty()) {
            return resolve(skillId, null).orElse(null);
        }
        SkillVersion baseline = new SkillVersion(skillId, "v1", spec,
                SkillVersion.Status.ACTIVE, List.of(), null, true, publishedBy, Instant.now());
        store.save(baseline);
        reload();
        log.info("SkillsHub 基线已建立 skill={} version=v1 fingerprint={}", skillId, spec.fingerprint());
        return baseline;
    }

    /** 灰度转正：把 GRAY 版本升级为 ACTIVE，旧 ACTIVE 归档。 */
    public SkillVersion promote(String skillId, String version) {
        SkillVersion target = store.find(skillId, version)
                .orElseThrow(() -> new IllegalArgumentException("版本不存在: " + skillId + "/" + version));
        if (target.status() != SkillVersion.Status.GRAY) {
            throw new IllegalStateException("仅灰度版本可转正，当前状态=" + target.status());
        }
        if (requireGate && !target.gatePassed()) {
            throw new IllegalStateException("灰度转正被门禁阻断：版本未通过门禁");
        }
        store.list(skillId).stream()
                .filter(v -> v.status() == SkillVersion.Status.ACTIVE)
                .forEach(v -> store.updateStatus(skillId, v.version(), SkillVersion.Status.ARCHIVED));
        store.updateStatus(skillId, version, SkillVersion.Status.ACTIVE);
        reload();
        broadcast(skillId, version, "ACTIVE");
        log.info("技能灰度已转正 skill={} version={}", skillId, version);
        return store.find(skillId, version).orElseThrow();
    }

    /** 回滚：回到上一个 ACTIVE 版本（将其重新设为 ACTIVE，当前 ACTIVE 归档）。 */
    public SkillVersion rollback(String skillId) {
        List<SkillVersion> versions = store.list(skillId);
        List<SkillVersion> archived = versions.stream()
                .filter(v -> v.status() == SkillVersion.Status.ARCHIVED)
                .sorted(Comparator.comparingInt((SkillVersion v) -> versionNumber(v.version())).reversed())
                .toList();
        if (archived.isEmpty()) {
            throw new IllegalStateException("没有可回滚的历史版本: " + skillId);
        }
        SkillVersion previous = archived.get(0);
        versions.stream()
                .filter(v -> v.status() == SkillVersion.Status.ACTIVE)
                .forEach(v -> store.updateStatus(skillId, v.version(), SkillVersion.Status.ARCHIVED));
        store.updateStatus(skillId, previous.version(), SkillVersion.Status.ACTIVE);
        reload();
        broadcast(skillId, previous.version(), "ACTIVE");
        log.warn("技能已回滚 skill={} -> version={}", skillId, previous.version());
        return store.find(skillId, previous.version()).orElseThrow();
    }

    public List<SkillVersion> history(String skillId) {
        return snapshot.get().getOrDefault(skillId, List.of());
    }

    public List<Map<String, Object>> historyView(String skillId) {
        return history(skillId).stream().map(v -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("skillId", v.skillId());
            m.put("version", v.version());
            m.put("status", v.status().name());
            m.put("grayTenants", v.grayTenants());
            m.put("gatePassed", v.gatePassed());
            m.put("gateReportId", v.gateReportId());
            m.put("fingerprint", v.spec().fingerprint());
            m.put("publishedBy", v.publishedBy());
            m.put("createdAt", v.createdAt().toString());
            return m;
        }).collect(Collectors.toList());
    }

    private void broadcast(String skillId, String version, String status) {
        // 广播失败不应阻断发布主流程：本地快照已生效，其它 Pod 仍可经 /reload 兜底。
        try {
            String msg = objectMapper.writeValueAsString(
                    Map.of("skillId", skillId, "version", version, "status", status));
            redis.convertAndSend(channel, msg);
        } catch (Exception e) {
            log.warn("技能变更广播失败（不影响本地发布） skill={} version={}: {}",
                    skillId, version, e.getMessage());
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            Map<?, ?> m = objectMapper.readValue(body, Map.class);
            log.info("收到技能变更通知，重载快照 skill={} version={}", m.get("skillId"), m.get("version"));
            reload();
        } catch (Exception e) {
            log.error("处理技能变更通知失败", e);
        }
    }

    private static int versionNumber(String version) {
        if (version == null || !version.startsWith("v")) return 0;
        try {
            return Integer.parseInt(version.substring(1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
