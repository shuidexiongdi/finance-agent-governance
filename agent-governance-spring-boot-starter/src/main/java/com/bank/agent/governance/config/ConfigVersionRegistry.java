package com.bank.agent.governance.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 配置版本注册表：管理意图树/权限/提示词等治理配置。
 * - 发布：写 Redis Hash + Pub/Sub 通知，各 Pod 原子切换内存快照；
 * - 回滚：从本地历史栈取出上一版本重新发布；
 * - 灰度：按 tenantId 判断配置是否对该租户生效。
 *
 * 每次变更都会改变版本号，天然留下变更审计线索。
 */
public class ConfigVersionRegistry implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(ConfigVersionRegistry.class);
    public static final String KEY_INTENT_TREE = "intent-tree";

    private final GovernanceProperties props;
    private final StringRedisTemplate redis;
    private final RedisMessageListenerContainer container;
    private final ObjectMapper objectMapper;
    private final ResourceLoader resourceLoader;

    private final AtomicReference<ConfigSnapshot> current =
            new AtomicReference<>(ConfigSnapshot.initial());
    private final Deque<ConfigSnapshot> history = new ArrayDeque<>();

    public ConfigVersionRegistry(GovernanceProperties props,
                                 StringRedisTemplate redis,
                                 RedisMessageListenerContainer container,
                                 ObjectMapper objectMapper,
                                 ResourceLoader resourceLoader) {
        this.props = props;
        this.redis = redis;
        this.container = container;
        this.objectMapper = objectMapper;
        this.resourceLoader = resourceLoader;
    }

    @PostConstruct
    public void start() {
        // 初始快照：从 classpath 读取意图树，作为 version 1 的基线
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put(KEY_INTENT_TREE, loadClasspathYaml(props.getConfig().getIntentTreePath()));
        ConfigSnapshot initial = new ConfigSnapshot(1L, entries,
                List.copyOf(props.getConfig().getGrayTenants()), Instant.now());
        current.set(initial);
        if (props.getConfig().isRefreshEnabled()) {
            container.addMessageListener(this,
                    ChannelTopic.of(props.getConfig().getTopic()));
            log.info("配置热更新已订阅 topic={}", props.getConfig().getTopic());
        }
    }

    @PreDestroy
    public void stop() {
        if (props.getConfig().isRefreshEnabled()) {
            container.removeMessageListener(this,
                    ChannelTopic.of(props.getConfig().getTopic()));
        }
    }

    public ConfigSnapshot current() {
        return current.get();
    }

    public String config(String key) {
        return current.get().entries().get(key);
    }

    public boolean isGrayEnabled(String tenantId) {
        List<String> gray = current.get().grayTenants();
        return gray.isEmpty() || gray.contains(tenantId);
    }

    /**
     * 发布新版本。新版本全量替换配置项（未提供 key 视为删除）。
     */
    public ConfigSnapshot publish(Map<String, String> entries, List<String> grayTenants) {
        long nextVersion = current.get().version() + 1;
        ConfigSnapshot snapshot = new ConfigSnapshot(
                nextVersion,
                Map.copyOf(entries),
                grayTenants == null ? List.of() : List.copyOf(grayTenants),
                Instant.now());

        String key = props.getConfig().getKeyPrefix() + nextVersion;
        Map<String, String> redisHash = new HashMap<>(entries);
        if (grayTenants != null && !grayTenants.isEmpty()) {
            redisHash.put("__gray_tenants__", String.join(",", grayTenants));
        }
        redis.opsForHash().putAll(key, redisHash);
        redis.expire(key, Duration.ofDays(30));

        apply(snapshot);
        try {
            redis.convertAndSend(props.getConfig().getTopic(),
                    objectMapper.writeValueAsString(Map.of("version", nextVersion)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("发布配置通知失败", e);
        }
        log.info("治理配置发布成功 version={} keys={}", nextVersion, entries.keySet());
        return snapshot;
    }

    /** 回滚到上一版本，并作为新版本重新发布，保证各 Pod 一致。 */
    public ConfigSnapshot rollback() {
        ConfigSnapshot previous;
        synchronized (history) {
            previous = history.pollFirst();
        }
        if (previous == null) {
            throw new IllegalStateException("没有可回滚的历史版本");
        }
        log.warn("治理配置回滚到内容版本={}", previous.version());
        return publish(previous.entries(), previous.grayTenants());
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            long version = objectMapper.readTree(body).path("version").asLong();
            if (version <= current.get().version()) {
                return; // 自己发布的消息或过期消息
            }
            String key = props.getConfig().getKeyPrefix() + version;
            Map<Object, Object> raw = redis.opsForHash().entries(key);
            if (raw.isEmpty()) {
                log.error("收到配置通知但 Redis 中无内容 version={}", version);
                return;
            }
            Map<String, String> entries = new LinkedHashMap<>();
            raw.forEach((k, v) -> entries.put(String.valueOf(k), String.valueOf(v)));
            // 灰度名单也随快照发布，约定放在特殊 key 中，逗号分隔
            String grayCsv = entries.remove("__gray_tenants__");
            List<String> gray = grayCsv == null || grayCsv.isBlank()
                    ? List.of() : List.of(grayCsv.split(","));
            apply(new ConfigSnapshot(version, entries, gray, Instant.now()));
            log.info("治理配置热更新生效 version={}", version);
        } catch (Exception e) {
            log.error("处理配置变更通知失败", e);
        }
    }

    private void apply(ConfigSnapshot snapshot) {
        synchronized (history) {
            history.addFirst(current.get());
            while (history.size() > props.getConfig().getHistorySize()) {
                history.removeLast();
            }
        }
        current.set(snapshot);
    }

    private String loadClasspathYaml(String path) {
        if (path == null || path.isBlank()) {
            return "intents: []";
        }
        try {
            Resource resource = resourceLoader.getResource(path);
            if (!resource.exists()) {
                log.warn("意图树资源不存在 {}，使用空配置", path);
                return "intents: []";
            }
            try (var in = resource.getInputStream()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取意图树失败: " + path, e);
        }
    }

    /** 不可变配置快照。 */
    public record ConfigSnapshot(
            long version,
            Map<String, String> entries,
            List<String> grayTenants,
            Instant updatedAt) {

        static ConfigSnapshot initial() {
            return new ConfigSnapshot(0L, Map.of(), List.of(), Instant.EPOCH);
        }
    }
}
