package com.bank.agent.governance.context;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.observability.LayerType;
import com.bank.agent.governance.observability.MetricsRegistry;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * 身份与链路上下文注入：必须最先执行，保证后续意图/权限/审计都能拿到同一份上下文。
 * 同时作为 access（接入）层的埋点入口：记录请求量、耗时、鉴权结果与拒绝。
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TenantContextFilter extends OncePerRequestFilter {

    private final GovernanceProperties.Auth props;
    private final JwtTokenParser parser;
    private final ObjectProvider<Tracer> tracerProvider;
    private final MetricsRegistry metrics;

    /** 兼容旧构造器（无指标埋点），供已有子类与测试使用。 */
    public TenantContextFilter(GovernanceProperties.Auth props,
                               JwtTokenParser parser,
                               ObjectProvider<Tracer> tracerProvider) {
        this(props, parser, tracerProvider, null);
    }

    public TenantContextFilter(GovernanceProperties.Auth props,
                               JwtTokenParser parser,
                               ObjectProvider<Tracer> tracerProvider,
                               MetricsRegistry metrics) {
        this.props = props;
        this.parser = parser;
        this.tracerProvider = tracerProvider;
        this.metrics = metrics;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        long start = System.nanoTime();
        String scenario = null;
        String decision = "DENIED";
        boolean authenticated = false;
        if (metrics != null) {
            metrics.active(LayerType.ACCESS, "request", 1);
        }
        try {
            AgentContext context = props.isEnabled() ? parser.parse(request) : null;
            if (context == null) {
                if (!props.isAllowAnonymous()) {
                    // 未认证请求：access 层记为拒绝，reason=unauthorized
                    if (metrics != null) {
                        metrics.recordBlocked(LayerType.ACCESS, "unauthorized", scenario);
                    }
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write("{\"code\":401,\"message\":\"missing or invalid token\"}");
                    return;
                }
                context = AgentContext.anonymous(props.getAnonymousTenant());
                decision = "ANONYMOUS";
            } else {
                decision = "AUTHENTICATED";
                authenticated = true;
            }
            scenario = context.scenario();
            AgentContext withTrace = new AgentContext(
                    context.tenantId(), context.userId(), context.channel(),
                    context.sessionId(), context.roles(), context.scenario(), resolveTraceId());
            AgentContextHolder.set(withTrace);
            chain.doFilter(request, response);
        } finally {
            if (metrics != null) {
                long latencyMs = (System.nanoTime() - start) / 1_000_000;
                // 请求总量与耗时（outcome 维度）
                metrics.record(LayerType.ACCESS, "request", scenario, latencyMs, authenticated, null);
                // 鉴权结果分布
                metrics.recordDecision(LayerType.ACCESS, decision, scenario, authenticated);
                metrics.active(LayerType.ACCESS, "request", -1);
            }
            AgentContextHolder.clear();
        }
    }

    private String resolveTraceId() {
        String fromMdc = MDC.get(AgentContextHolder.MDC_TRACE);
        if (fromMdc != null && !fromMdc.isBlank()) {
            return fromMdc;
        }
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer != null && tracer.currentSpan() != null
                && tracer.currentSpan().context() != null) {
            String traceId = tracer.currentSpan().context().traceId();
            if (traceId != null && !traceId.isBlank()) {
                return traceId;
            }
        }
        return UUID.randomUUID().toString().replace("-", "");
    }
}
