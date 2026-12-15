package com.bank.agent.governance.context;

import jakarta.servlet.http.HttpServletRequest;

/** JWT 解析器：可替换为行内统一认证的实现。 */
public interface JwtTokenParser {

    /**
     * 从请求解析出身份上下文。返回 null 表示无有效令牌。
     */
    AgentContext parse(HttpServletRequest request);
}
