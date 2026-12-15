package com.bank.agent.governance.common;

/**
 * 技能权限模式。
 * <ul>
 *   <li>{@code NONE}   —— 不额外限制，技能对 Agent 可见可调用；</li>
 *   <li>{@code FILTER} —— 从 Agent 可见技能列表中移除，模型看不到该技能；</li>
 *   <li>{@code REJECT} —— 可见但调用时直接拒绝，用于明确记录"越权被拦截"。</li>
 * </ul>
 */
public enum AclMode {
    NONE,
    FILTER,
    REJECT
}
