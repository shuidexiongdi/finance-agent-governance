package com.bank.agent.governance.context;

import org.slf4j.MDC;

/**
 * 上下文持有者：Servlet 线程用 ThreadLocal；异步/Reactor 场景请在边界显式
 * {@link #set(AgentContext)} / {@link #clear()}，或在 Reactor 中使用 contextWrite。
 */
public final class AgentContextHolder {

    private static final ThreadLocal<AgentContext> HOLDER = new ThreadLocal<>();

    public static final String MDC_TENANT = "tenantId";
    public static final String MDC_USER = "userId";
    public static final String MDC_SESSION = "sessionId";
    public static final String MDC_CHANNEL = "channel";
    public static final String MDC_TRACE = "traceId";
    public static final String MDC_INTENT = "intentId";
    public static final String MDC_SKILL = "skillId";

    private AgentContextHolder() {}

    public static void set(AgentContext context) {
        HOLDER.set(context);
        if (context != null) {
            putMdc(context);
        }
    }

    public static AgentContext get() {
        return HOLDER.get();
    }

    public static AgentContext require() {
        AgentContext ctx = HOLDER.get();
        if (ctx == null) {
            throw new IllegalStateException("AgentContext 未初始化：请求是否经过 TenantContextFilter？");
        }
        return ctx;
    }

    public static void clear() {
        HOLDER.remove();
        MDC.remove(MDC_TENANT);
        MDC.remove(MDC_USER);
        MDC.remove(MDC_SESSION);
        MDC.remove(MDC_CHANNEL);
        MDC.remove(MDC_TRACE);
        MDC.remove(MDC_INTENT);
        MDC.remove(MDC_SKILL);
    }

    public static void putMdc(AgentContext context) {
        safePut(MDC_TENANT, context.tenantId());
        safePut(MDC_USER, context.userId());
        safePut(MDC_SESSION, context.sessionId());
        safePut(MDC_CHANNEL, context.channel());
        if (context.traceId() != null) {
            safePut(MDC_TRACE, context.traceId());
        }
    }

    public static void putIntent(String intentId) {
        safePut(MDC_INTENT, intentId);
    }

    public static void putSkill(String skillId) {
        safePut(MDC_SKILL, skillId);
    }

    private static void safePut(String key, String value) {
        if (value != null) {
            MDC.put(key, value);
        }
    }
}
