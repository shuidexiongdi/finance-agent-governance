package com.bank.qc.config;

import com.bank.agent.governance.config.GovernanceAutoConfiguration;
import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.JwtTokenParser;
import com.bank.agent.governance.context.TenantContextFilter;
import com.bank.agent.governance.observability.MetricsRegistry;
import com.bank.agent.governance.tenant.TenantSchemaResolver;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段三 prod profile：真实 PostgreSQL schema-per-tenant + 真实 Redis 租户隔离。
 *
 * 身份解析仍从 Header 读取（演示双租户验证；生产应替换为网关 JWT，见 application-prod.yml 注释）。
 * 每个租户一个 HikariDataSource，connectionInitSql 绑定 search_path 与 app.current_tenant（供 RLS）。
 */
@AutoConfiguration(before = GovernanceAutoConfiguration.class)
@Profile("prod")
public class ProdTenantConfig {

    private static final Logger log = LoggerFactory.getLogger(ProdTenantConfig.class);

    @Bean
    @ConditionalOnMissingBean
    public JwtTokenParser jwtTokenParser() {
        return request -> {
            String tenant = request.getHeader("X-Tenant-Id");
            if (tenant == null || tenant.isBlank()) {
                return null;
            }
            String user = header(request, "X-User-Id", "qc-user");
            String channel = header(request, "X-Channel", "web");
            String session = header(request, "X-Session-Id", "prod-session");
            String roles = request.getHeader("X-Roles");
            List<String> roleList = roles == null || roles.isBlank()
                    ? List.of("QC") : List.of(roles.split(","));
            String scenario = header(request, "X-Scenario-Id", "contract_callback_qc");
            return new AgentContext(tenant, user, channel, session, roleList, scenario, null);
        };
    }

    @Bean
    @ConditionalOnMissingBean
    public TenantContextFilter tenantContextFilter(GovernanceProperties props,
                                                   JwtTokenParser parser,
                                                   ObjectProvider<Tracer> tracerProvider,
                                                   MetricsRegistry metricsRegistry) {
        return new TenantContextFilter(props.getAuth(), parser, tracerProvider, metricsRegistry);
    }

    /**
     * prod 下用真实 Redis 连接工厂提供 Pub/Sub 监听容器，
     * 供 Starter 的 ConfigVersionRegistry 热更新配置（demo 由 InMemoryRedisConfig 提供）。
     */
    @Bean
    @ConditionalOnMissingBean
    public RedisMessageListenerContainer redisMessageListenerContainer(RedisConnectionFactory factory) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(factory);
        return container;
    }

    /**
     * 提供 tenantDataSources Map（schema→DataSource），由 Starter 的 TenantIsolationAutoConfiguration 消费。
     * JDBC URL / 凭据从环境变量读取，不写死。
     */
    @Bean(name = "tenantDataSources")
    public Map<String, DataSource> tenantDataSources(GovernanceProperties props) {
        var tenantProps = props.getTenant();
        String url = System.getenv().getOrDefault("PG_URL", "jdbc:postgresql://localhost:5432/contract_qc");
        String user = System.getenv().getOrDefault("PG_USER", "qc_app");
        String password = System.getenv("PG_PASSWORD");
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("PG_PASSWORD 必须通过环境变量提供");
        }
        String driver = "org.postgresql.Driver";

        TenantSchemaResolver resolver = new TenantSchemaResolver(tenantProps);
        Map<String, DataSource> dataSources = new LinkedHashMap<>();

        // public 兜底数据源（只做 DDL/管理，不放业务数据）
        HikariDataSource defaultDs = buildDs(url, user, password, driver, "public", "public");
        dataSources.put(tenantProps.getDefaultSchema(), defaultDs);

        for (String tenant : tenantProps.getTenants()) {
            String schema = resolver.schemaOf(tenant);
            HikariDataSource ds = buildDs(url, user, password, driver, schema, tenant);
            dataSources.put(schema, ds);
            log.info("租户数据源已注册 tenant={} schema={}", tenant, schema);
        }
        return dataSources;
    }

    private HikariDataSource buildDs(String url, String user, String password, String driver,
                                     String schema, String tenantForRls) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(url);
        ds.setUsername(user);
        ds.setPassword(password);
        ds.setDriverClassName(driver);
        ds.setMaximumPoolSize(10);
        ds.setPoolName("tenant-pool-" + schema);
        // 每个连接建立时绑定 search_path + app.current_tenant + app.current_schema。
        // PG JDBC 的 connectionInitSql 只接受单条语句，用 SELECT set_config(...) 一次设置多个 GUC。
        // set_config 第三参数 true=事务内有效；连接初始化不在事务中，false=会话级持久。
        // app.current_schema 供 RLS 策略做第二条件校验（schema 绑定），防止跨 schema 越权写入。
        ds.setConnectionInitSql("SELECT set_config('search_path', '" + safeLiteral(schema + ", public") +
                "', false), set_config('app.current_tenant', '" + safeLiteral(tenantForRls) +
                "', false), set_config('app.current_schema', '" + safeLiteral(schema) + "', false)");
        return ds;
    }

    private static String safeLiteral(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    private static String header(HttpServletRequest request, String name, String fallback) {
        String v = request.getHeader(name);
        return v == null || v.isBlank() ? fallback : v;
    }
}
