package com.bank.agent.governance.tenant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 多租户动态数据源：按当前 AgentContext.tenantId 路由到租户专属 schema 的连接池。
 *
 * 每个租户一个独立 HikariCP 连接池，connectionInitSql 绑定 {@code SET search_path TO <schema>, public}，
 * 因此不同租户的表在物理 schema 层面分离，无法互相读取（除非显式跨 schema 查询）。
 *
 * 无上下文时路由到 defaultSchema（通常不放业务表），配合 fail-closed 校验杜绝串租户。
 */
public class TenantRoutingDataSource extends AbstractRoutingDataSource {

    private static final Logger log = LoggerFactory.getLogger(TenantRoutingDataSource.class);

    private final TenantSchemaResolver resolver;
    private final String defaultSchema;

    public TenantRoutingDataSource(TenantSchemaResolver resolver,
                                   Map<String, DataSource> tenantDataSources,
                                   DataSource defaultDataSource,
                                   String defaultSchema) {
        this.resolver = resolver;
        this.defaultSchema = defaultSchema;

        Map<Object, Object> targets = new LinkedHashMap<>();
        tenantDataSources.forEach((schema, ds) -> targets.put(schema, ds));
        targets.putIfAbsent(defaultSchema, defaultDataSource);
        setTargetDataSources(targets);
        setDefaultTargetDataSource(defaultDataSource);

        // 启动时物化所有连接池，避免首次请求时才建连导致延迟抖动
        afterPropertiesSet();
        log.info("多租户数据源路由已装配 schemas={} default={}", targets.keySet(), defaultSchema);
    }

    @Override
    protected Object determineCurrentLookupKey() {
        return resolver.routeKeyOr(defaultSchema);
    }
}
