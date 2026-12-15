package com.bank.qc.config;

import com.bank.agent.governance.config.GovernanceProperties;
import org.apache.catalina.connector.Connector;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 阶段四-4：独立管理端口。
 *
 * <p>在同一个 ServletContext 上挂第二个 Tomcat Connector（管理端口），两个端口共享 Filter 链：
 * TenantContextFilter 注入身份、AdminPortIsolationFilter 保证 /admin/** 只能从管理端口访问。
 * 这样管理面与业务面在同一进程内隔离，部署成本低；生产可再叠加安全组限制来源 IP。</p>
 */
@Configuration
public class ManagementPortConfig {

    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> managementConnector(
            GovernanceProperties props) {
        return factory -> {
            int adminPort = props.getRbac().getAdminPort();
            if (!props.getRbac().isEnabled() || adminPort <= 0 || adminPort == factory.getPort()) {
                return;
            }
            Connector connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
            connector.setPort(adminPort);
            connector.setScheme("http");
            // 管理口只接受本机/内网来源由运维安全组控制；应用层用 AdminPortIsolationFilter 二次管控
            factory.addAdditionalTomcatConnectors(connector);
        };
    }
}
