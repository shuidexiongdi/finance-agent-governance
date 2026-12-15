package com.bank.agent.governance.observability;

import com.bank.agent.governance.runtime.InvocationHook;

import java.util.List;

/** Agent Hook 注册扩展点（SPI），用于注入自定义拦截逻辑。 */
public interface AgentHookProvider {

    List<InvocationHook> hooks();
}
