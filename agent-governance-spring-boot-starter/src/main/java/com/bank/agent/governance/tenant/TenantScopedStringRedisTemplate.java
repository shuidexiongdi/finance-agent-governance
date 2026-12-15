package com.bank.agent.governance.tenant;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 租户隔离的 Redis 模板：对数据 key 自动加 {@code tenant:{tenantId}:} 前缀，
 * 使 HITL 审批单等敏感数据跨租户不可见。
 *
 * 使用方式：作为独立 Bean（限定符 tenantScopedRedis）注入给需要隔离的组件，
 * 不全局替换 StringRedisTemplate——治理配置/安全策略需要全局 Pub/Sub 广播，不应按租户分片。
 *
 * 设计要点：
 * - 仅包裹数据 key，Pub/Sub channel 保持原样（全局广播）。
 * - 无上下文时 fail-closed，避免无租户归属的 key 落入默认命名空间造成串租户。
 * - 通过代理拦截所有 key 操作，覆盖 Starter 实际用法（get/set/hash/expire/delete/hasKey）。
 */
public class TenantScopedStringRedisTemplate extends StringRedisTemplate {

    private final String keyPrefix;
    private final boolean failClosed;
    private final ValueOperations<String, String> scopedValueOps;
    private final HashOperations<String, Object, Object> scopedHashOps;
    private final ValueOperations<String, String> delegateValueOps;
    private final HashOperations<String, Object, Object> delegateHashOps;

    public TenantScopedStringRedisTemplate(RedisConnectionFactory factory,
                                           GovernanceProperties.Tenant props) {
        setConnectionFactory(factory);
        afterPropertiesSet();
        this.keyPrefix = props.getRedisKeyPrefix();
        this.failClosed = props.isFailClosed();
        this.delegateValueOps = super.opsForValue();
        this.delegateHashOps = super.opsForHash();
        this.scopedValueOps = wrapValueOps();
        this.scopedHashOps = wrapHashOps();
    }

    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> wrapValueOps() {
        return (ValueOperations<String, String>) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{ValueOperations.class},
                (proxy, method, args) -> {
                    scopeFirstArg(args);
                    return invoke(method, delegateValueOps, args);
                });
    }

    @SuppressWarnings("unchecked")
    private HashOperations<String, Object, Object> wrapHashOps() {
        return (HashOperations<String, Object, Object>) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{HashOperations.class},
                (proxy, method, args) -> {
                    scopeFirstArg(args);
                    return invoke(method, delegateHashOps, args);
                });
    }

    private void scopeFirstArg(Object[] args) {
        if (args != null && args.length > 0 && args[0] instanceof String key) {
            args[0] = scope(key);
        }
    }

    private static Object invoke(Method method, Object target, Object[] args) {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException("Redis 操作失败", cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Redis 操作代理失败", e);
        }
    }

    /** 计算带租户前缀的实际 key。 */
    public String scope(String key) {
        AgentContext ctx = AgentContextHolder.get();
        if (ctx == null || ctx.tenantId() == null || ctx.tenantId().isBlank()) {
            if (failClosed) {
                throw new IllegalStateException("租户上下文缺失，拒绝 Redis 访问（fail-closed）");
            }
            return keyPrefix + "anonymous:" + key;
        }
        return keyPrefix + ctx.tenantId() + ":" + key;
    }

    @Override
    public ValueOperations<String, String> opsForValue() {
        return scopedValueOps;
    }

    @Override
    public HashOperations<String, Object, Object> opsForHash() {
        return scopedHashOps;
    }

    @Override
    public Boolean expire(String key, long timeout, TimeUnit unit) {
        return super.expire(scope(key), timeout, unit);
    }

    @Override
    public Boolean expire(String key, Duration timeout) {
        return super.expire(scope(key), timeout);
    }

    @Override
    public Boolean hasKey(String key) {
        return super.hasKey(scope(key));
    }

    @Override
    public Boolean delete(String key) {
        return super.delete(scope(key));
    }

    @Override
    public Long delete(Collection<String> keys) {
        List<String> scoped = new ArrayList<>();
        keys.forEach(k -> scoped.add(scope(k)));
        return super.delete(scoped);
    }

    /** 列举指定租户下某前缀的原始 key→值（供治理数据核对；生产走独立后台）。 */
    public Map<String, String> valuesByPrefixForTenant(String tenantId, String rawPrefix) {
        String scopedPrefix = keyPrefix + tenantId + ":" + rawPrefix;
        Map<String, String> out = new LinkedHashMap<>();
        for (String k : super.keys(scopedPrefix + "*")) {
            String v = super.opsForValue().get(k);
            if (v != null) {
                out.put(k.substring(scopedPrefix.length()), v);
            }
        }
        return out;
    }
}
