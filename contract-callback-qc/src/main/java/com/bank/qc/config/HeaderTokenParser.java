package com.bank.qc.config;

import com.bank.agent.governance.config.GovernanceAutoConfiguration;
import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.JwtTokenParser;
import com.bank.agent.governance.context.TenantContextFilter;
import com.bank.agent.governance.observability.MetricsRegistry;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;

import java.util.List;

/**
 * demo 模式身份解析器：从 HTTP Header 读取 tenant/user/channel/session。
 * 必须在 GovernanceAutoConfiguration 之前注册，才能通过 @ConditionalOnMissingBean
 * 覆盖 Starter 的默认 JWT 解析器。生产模式移除本配置，使用 Starter 的 JWT 解析器。
 */
@AutoConfiguration(before = GovernanceAutoConfiguration.class)
@Profile("demo")
public class HeaderTokenParser {

    @Bean
    @ConditionalOnMissingBean
    public JwtTokenParser jwtTokenParser() {
        return request -> {
            String tenant = request.getHeader("X-Tenant-Id");
            if (tenant == null || tenant.isBlank()) {
                return null;
            }
            String user = defaultIfBlank(request.getHeader("X-User-Id"), "demo-user");
            String channel = defaultIfBlank(request.getHeader("X-Channel"), "web");
            String session = defaultIfBlank(request.getHeader("X-Session-Id"), "demo-session");
            String roles = request.getHeader("X-Roles");
            List<String> roleList = roles == null || roles.isBlank()
                    ? List.of() : List.of(roles.split(","));
            String scenario = defaultIfBlank(request.getHeader("X-Scenario-Id"),
                    "contract_callback_qc");
            return new AgentContext(tenant, user, channel, session, roleList, scenario, null);
        };
    }

    /** 放行演示页面静态资源，API 仍走治理层身份校验。 */
    @Bean
    @ConditionalOnMissingBean
    public TenantContextFilter tenantContextFilter(GovernanceProperties props,
                                                   JwtTokenParser parser,
                                                   ObjectProvider<Tracer> tracerProvider,
                                                   MetricsRegistry metricsRegistry) {
        return new DemoTenantContextFilter(props.getAuth(), parser, tracerProvider, metricsRegistry);
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
