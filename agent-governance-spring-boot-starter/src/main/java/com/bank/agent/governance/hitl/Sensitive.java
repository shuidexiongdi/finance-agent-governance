package com.bank.agent.governance.hitl;

import com.bank.agent.governance.common.RiskLevel;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记敏感工具：调用前强制挂起等待人工审批。
 * 用法：
 * <pre>
 * &#64;Sensitive(value = "credit.limit_change", level = RiskLevel.HIGH,
 *             approverRole = "RISK_MANAGER", reason = "信贷额度变更")
 * public void changeLimit(...) { ... }
 * </pre>
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface Sensitive {
    /** 工具/技能标识，为空则取方法名。 */
    String value() default "";
    RiskLevel level() default RiskLevel.HIGH;
    String approverRole() default "RISK_MANAGER";
    String reason() default "";
}
