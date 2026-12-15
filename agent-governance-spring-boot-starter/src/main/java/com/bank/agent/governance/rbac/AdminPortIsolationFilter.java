package com.bank.agent.governance.rbac;

import com.bank.agent.governance.config.GovernanceProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 阶段四-4：管理端口隔离。
 *
 * <p>管理面接口（默认 {@code /admin/**}）只能从管理端口访问；从业务端口访问一律 403。
 * 业务接口保持双端口可访问（管理页面在同一应用内聚合业务数据，避免跨域）。</p>
 *
 * <p>这是网络层之外的应用层二次管控：生产环境应同时用安全组/iptables 限制管理端口来源 IP。</p>
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class AdminPortIsolationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AdminPortIsolationFilter.class);

    private final GovernanceProperties.Rbac props;

    public AdminPortIsolationFilter(GovernanceProperties.Rbac props) {
        this.props = props;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!props.isEnabled() || !props.isIsolatePorts()) {
            chain.doFilter(request, response);
            return;
        }
        String path = request.getRequestURI();
        boolean adminPath = path.equals("/admin") || path.startsWith(props.getAdminPathPrefix());
        if (adminPath && request.getLocalPort() != props.getAdminPort()) {
            log.warn("管理路径跨端口访问被拒绝 path={} port={} expectedAdminPort={}",
                    path, request.getLocalPort(), props.getAdminPort());
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":403,\"message\":\"management API only on admin port "
                    + props.getAdminPort() + "\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
