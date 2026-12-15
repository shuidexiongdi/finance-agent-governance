package com.bank.agent.governance.security;

import com.bank.agent.governance.config.ConfigVersionRegistry;
import com.bank.agent.governance.config.GovernanceProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 从 ConfigVersionRegistry 读取输入安全策略。
 * - 配置中心存在 security-policy key 时，按 JSON 反序列化并随版本热更新；
 * - 未配置时，用 GovernanceProperties 的默认规则生成策略。
 */
public class ConfigBackedSecurityPolicyRepository implements SecurityPolicyRepository {

    private static final Logger log = LoggerFactory.getLogger(ConfigBackedSecurityPolicyRepository.class);

    private final ConfigVersionRegistry registry;
    private final GovernanceProperties.Security props;
    private final ObjectMapper objectMapper;
    private final AtomicReference<VersionedPolicy> cache = new AtomicReference<>();

    public ConfigBackedSecurityPolicyRepository(ConfigVersionRegistry registry,
                                                GovernanceProperties props,
                                                ObjectMapper objectMapper) {
        this.registry = registry;
        this.props = props.getSecurity();
        this.objectMapper = objectMapper;
    }

    @Override
    public SecurityPolicy current(String tenantId) {
        ConfigVersionRegistry.ConfigSnapshot snapshot = registry.current();
        VersionedPolicy cached = cache.get();
        if (cached != null && cached.version() == snapshot.version()) {
            return cached.policy();
        }

        SecurityPolicy policy = null;
        String json = snapshot.entries().get(props.getPolicyKey());
        if (json != null && !json.isBlank()) {
            try {
                policy = objectMapper.readValue(json, SecurityPolicy.class);
                log.info("输入安全策略已加载 version={} rules={}", snapshot.version(), policy.getRules().size());
            } catch (Exception e) {
                log.error("输入安全策略解析失败，回退默认策略 version={}", snapshot.version(), e);
            }
        }
        if (policy == null) {
            policy = defaultPolicy(snapshot.version());
        }
        cache.set(new VersionedPolicy(snapshot.version(), policy));
        return policy;
    }

    /** 用配置里的注入模式/敏感词生成默认策略。 */
    private SecurityPolicy defaultPolicy(long version) {
        List<SecurityPolicy.Rule> rules = new ArrayList<>();
        for (String pattern : props.getInjectionPatterns()) {
            if (pattern != null && !pattern.isBlank()) {
                rules.add(new SecurityPolicy.Rule(
                        "INJ-" + rules.size(),
                        "PROMPT_INJECTION",
                        pattern,
                        SecurityAction.BLOCK,
                        1.0,
                        "提示词注入防护",
                        true));
            }
        }
        for (String word : props.getSensitiveWords()) {
            if (word != null && !word.isBlank()) {
                rules.add(new SecurityPolicy.Rule(
                        "SENS-" + rules.size(),
                        "SENSITIVE_WORD",
                        regexQuote(word),
                        SecurityAction.WARN,
                        0.5,
                        "敏感内容审核",
                        true));
            }
        }
        SecurityAction defaultAction;
        try {
            defaultAction = SecurityAction.valueOf(props.getDefaultAction().toUpperCase());
        } catch (Exception e) {
            defaultAction = SecurityAction.WARN;
        }
        return new SecurityPolicy("v" + version, props.isEnabled(), props.isFailOpen(),
                defaultAction, props.getWarnThreshold(), props.getBlockThreshold(), rules);
    }

    /** 敏感词按字面量匹配，避免用户输入里的正则元字符造成误判。 */
    private static String regexQuote(String word) {
        return java.util.regex.Pattern.quote(word);
    }

    private record VersionedPolicy(long version, SecurityPolicy policy) {}
}
