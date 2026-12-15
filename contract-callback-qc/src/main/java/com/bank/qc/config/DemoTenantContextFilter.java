package com.bank.qc.config;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.JwtTokenParser;
import com.bank.agent.governance.context.TenantContextFilter;
import com.bank.agent.governance.observability.MetricsRegistry;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;

/**
 * demo 模式专用 Filter：放行静态页面资源，其余请求保持治理层原有身份校验逻辑。
 * 仅用于本地演示；生产环境由网关统一处理静态资源，不应放行。
 */
public class DemoTenantContextFilter extends TenantContextFilter {

    public DemoTenantContextFilter(GovernanceProperties.Auth props,
                                   JwtTokenParser parser,
                                   ObjectProvider<Tracer> tracerProvider,
                                   MetricsRegistry metrics) {
        super(props, parser, tracerProvider, metrics);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.equals("/") || path.equals("/index.html")
                || path.equals("/admin") || path.equals("/admin.html")
                || path.equals("/favicon.ico") || path.startsWith("/static/")
                || path.startsWith("/actuator/");
    }
}
