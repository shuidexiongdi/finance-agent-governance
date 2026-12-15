package com.bank.agent.governance.rbac;

import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;

/** 拦截 @RequirePermission 注解，调用 RbacGuard 统一鉴权。 */
@Aspect
public class RbacAspect {

    private final RbacGuard guard;

    public RbacAspect(RbacGuard guard) {
        this.guard = guard;
    }

    @Before("@annotation(required)")
    public void check(org.aspectj.lang.JoinPoint jp, RequirePermission required) {
        if (required == null) {
            return;
        }
        guard.require(required.value());
    }
}
