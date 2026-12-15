package com.bank.agent.governance.context;

import com.bank.agent.governance.config.GovernanceProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;

/**
 * 默认 HMAC JWT 解析器。生产建议实现 JwtTokenParser 接入行内统一认证（OAuth2/JWT 验签中心）。
 */
public class DefaultJwtTokenParser implements JwtTokenParser {

    private static final Logger log = LoggerFactory.getLogger(DefaultJwtTokenParser.class);

    private final GovernanceProperties.Auth props;
    private final SecretKey key;

    public DefaultJwtTokenParser(GovernanceProperties.Auth props) {
        this.props = props;
        if (props.getSecret() == null || props.getSecret().getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("agent.governance.auth.secret 长度必须 >= 32 字节");
        }
        this.key = Keys.hmacShaKeyFor(props.getSecret().getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public AgentContext parse(HttpServletRequest request) {
        String header = request.getHeader(props.getHeader());
        if (header == null || !header.startsWith(props.getBearerPrefix())) {
            return null;
        }
        String token = header.substring(props.getBearerPrefix().length()).trim();
        try {
            var builder = Jwts.parser().verifyWith(key);
            if (props.getIssuer() != null && !props.getIssuer().isEmpty()) {
                builder.requireIssuer(props.getIssuer());
            }
            Claims claims = builder.build()
                    .parseSignedClaims(token)
                    .getPayload();

            return new AgentContext(
                    str(claims, props.getTenantClaim()),
                    str(claims, props.getUserClaim()),
                    str(claims, props.getChannelClaim()),
                    str(claims, props.getSessionClaim()),
                    roles(claims.get(props.getRolesClaim())),
                    null // traceId 由 Filter 从 MDC/Tracer 注入
            );
        } catch (JwtException | IllegalArgumentException e) {
            log.warn("JWT 校验失败: {}", e.getMessage());
            return null;
        }
    }

    private static String str(Claims claims, String key) {
        Object v = claims.get(key);
        return v == null ? null : v.toString();
    }

    @SuppressWarnings("unchecked")
    private static List<String> roles(Object value) {
        if (value instanceof Collection<?> c) {
            return c.stream().map(String::valueOf).toList();
        }
        if (value instanceof String s && !s.isBlank()) {
            return List.of(s.split(","));
        }
        return List.of();
    }
}
