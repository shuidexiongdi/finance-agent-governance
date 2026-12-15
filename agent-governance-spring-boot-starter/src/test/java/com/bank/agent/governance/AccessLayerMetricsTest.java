package com.bank.agent.governance;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.context.JwtTokenParser;
import com.bank.agent.governance.context.TenantContextFilter;
import com.bank.agent.governance.observability.MetricsRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.search.Search;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** access（接入）层指标：正常鉴权、401 拒绝、活跃计数配平。 */
class AccessLayerMetricsTest {

    @AfterEach
    void clearContext() {
        AgentContextHolder.clear();
    }

    private GovernanceProperties.Auth authProps(boolean allowAnonymous) {
        GovernanceProperties.Auth auth = new GovernanceProperties.Auth();
        auth.setEnabled(true);
        auth.setAllowAnonymous(allowAnonymous);
        return auth;
    }

    private JwtTokenParser parser() {
        return request -> {
            String tenant = request.getHeader("X-Tenant-Id");
            if (tenant == null || tenant.isBlank()) {
                return null;
            }
            return new AgentContext(tenant, "u1", "web", "s1", List.of("QC"), "scenario-a", null);
        };
    }

    private TenantContextFilter filter(boolean allowAnonymous, MetricsRegistry metrics) {
        ObjectProvider<Tracer> tracers = new NoOpObjectProvider<>();
        return new TenantContextFilter(authProps(allowAnonymous), parser(), tracers, metrics);
    }

    @Test
    void authenticatedRequestRecordsAccessMetrics() throws Exception {
        MetricsRegistry metrics = new MetricsRegistry(null, "test.access", true);
        TenantContextFilter filter = filter(false, metrics);

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Tenant-Id", "bank-a");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter.doFilter(req, resp, (r, s) -> {});

        assertEquals(200, resp.getStatus());
        assertCounter(metrics, "test.access.access.request.count", "outcome", "success");
        assertCounter(metrics, "test.access.access.decision.count", "decision", "authenticated");
        assertTimer(metrics, "test.access.access.request.duration", "outcome", "success");
        assertGaugeZero(metrics, "test.access.access.request.active");
    }

    @Test
    void unauthorizedRequestRecordsBlockedAndDenied() throws Exception {
        MetricsRegistry metrics = new MetricsRegistry(null, "test.access", true);
        TenantContextFilter filter = filter(false, metrics);

        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter.doFilter(req, resp, (r, s) -> fail("未认证请求不应进入下游"));

        assertEquals(401, resp.getStatus());
        assertCounter(metrics, "test.access.access.blocked.count", "reason", "unauthorized");
        assertCounter(metrics, "test.access.access.decision.count", "decision", "denied");
        assertCounter(metrics, "test.access.access.request.count", "outcome", "failure");
        assertGaugeZero(metrics, "test.access.access.request.active");
    }

    @Test
    void anonymousRequestRecordsAnonymousDecision() throws Exception {
        MetricsRegistry metrics = new MetricsRegistry(null, "test.access", true);
        TenantContextFilter filter = filter(true, metrics);

        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter.doFilter(req, resp, (r, s) -> {});

        assertEquals(200, resp.getStatus());
        assertCounter(metrics, "test.access.access.decision.count", "decision", "anonymous");
        assertCounter(metrics, "test.access.access.request.count", "outcome", "failure");
    }

    private static void assertCounter(MetricsRegistry metrics, String name, String tag, String value) {
        double count = Search.in(metrics.delegate()).name(name).tag(tag, value).counters()
                .stream().mapToDouble(c -> c.count()).sum();
        assertTrue(count > 0, "counter 应存在: " + name + "{" + tag + "=" + value + "}, count=" + count);
    }

    private static void assertTimer(MetricsRegistry metrics, String name, String tag, String value) {
        long count = Search.in(metrics.delegate()).name(name).tag(tag, value).timers()
                .stream().mapToLong(t -> t.count()).sum();
        assertTrue(count > 0, "timer 应存在: " + name + "{" + tag + "=" + value + "}, count=" + count);
    }

    private static void assertGaugeZero(MetricsRegistry metrics, String name) {
        MeterRegistry registry = metrics.delegate();
        double value = registry.get(name).gauge() == null ? 0.0 : registry.get(name).gauge().value();
        assertEquals(0.0, value, "活跃计数应配平: " + name);
    }

    /** ObjectProvider 空实现：getIfAvailable 返回 null，过滤器回退随机 traceId。 */
    private static class NoOpObjectProvider<T> implements ObjectProvider<T> {
        public T getObject(Object... args) { return null; }
        public T getIfAvailable() { return null; }
        public T getIfUnique() { return null; }
        public T getObject() { return null; }
    }
}
