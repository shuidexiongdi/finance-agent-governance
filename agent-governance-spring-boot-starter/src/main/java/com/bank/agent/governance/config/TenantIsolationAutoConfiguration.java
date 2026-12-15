package com.bank.agent.governance.config;

import com.bank.agent.governance.tenant.TenantRoutingDataSource;
import com.bank.agent.governance.tenant.TenantSchemaResolver;
import com.bank.agent.governance.tenant.TenantScopedStringRedisTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import javax.sql.DataSource;
import java.util.Map;

/**
 * 阶段三多租户隔离自动装配。仅当 {@code agent.governance.tenant.enabled=true} 时生效。
 *
 * 依赖业务工程提供两个 Bean：
 * - {@code tenantDataSources}：Map&lt;schema名, DataSource&gt;，每个连接池 connectionInitSql 绑定对应 schema；
 * - {@code defaultDataSource}：兜底数据源（通常为 public schema）。
 *
 * Redis 隔离模板需要 RedisConnectionFactory；若业务未提供租户数据源映射，本配置安全降级为不装配路由，
 * 由业务自行定义 DataSource。
 */
@AutoConfiguration(after = GovernanceAutoConfiguration.class)
@EnableConfigurationProperties(GovernanceProperties.class)
@ConditionalOnProperty(prefix = "agent.governance.tenant", name = "enabled", havingValue = "true")
public class TenantIsolationAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(TenantIsolationAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public TenantSchemaResolver tenantSchemaResolver(GovernanceProperties props) {
        return new TenantSchemaResolver(props.getTenant());
    }

    /**
     * 租户隔离 Redis 模板。限定符 bean 名 tenantScopedRedis，供 ApprovalService 优先注入。
     */
    @Bean(name = "tenantScopedRedis")
    @ConditionalOnMissingBean(name = "tenantScopedRedis")
    public TenantScopedStringRedisTemplate tenantScopedRedis(RedisConnectionFactory factory,
                                                             GovernanceProperties props) {
        log.info("租户隔离 Redis 模板已装配 keyPrefix={}", props.getTenant().getRedisKeyPrefix());
        return new TenantScopedStringRedisTemplate(factory, props.getTenant());
    }

    /**
     * 动态数据源路由：若业务提供了 tenantDataSources Map 与 defaultDataSource，则装配为 @Primary DataSource。
     * 使用 ObjectProvider 避免未定义时启动失败。
     */
    @Bean
    @ConditionalOnMissingBean(TenantRoutingDataSource.class)
    public DataSource tenantRoutingDataSource(
            TenantSchemaResolver resolver,
            GovernanceProperties props,
            ObjectProvider<Map<String, DataSource>> tenantDataSourcesProvider,
            ObjectProvider<DataSource> dataSourceProvider) {
        Map<String, DataSource> tenantDataSources = tenantDataSourcesProvider.getIfAvailable(Map::of);
        if (tenantDataSources.isEmpty()) {
            log.warn("tenant.enabled=true 但未提供 tenantDataSources，跳过动态数据源路由装配");
            DataSource fallback = dataSourceProvider.getIfAvailable();
            if (fallback != null) {
                return fallback;
            }
            throw new IllegalStateException("租户隔离已开启但缺少数据源，请配置 tenantDataSources 或关闭 tenant.enabled");
        }
        DataSource defaultDs = tenantDataSources.get(props.getTenant().getDefaultSchema());
        if (defaultDs == null) {
            defaultDs = tenantDataSources.values().iterator().next();
        }
        return new TenantRoutingDataSource(resolver, tenantDataSources, defaultDs,
                props.getTenant().getDefaultSchema());
    }
}
