package com.bank.agent.governance.agui;

import com.bank.agent.governance.runtime.AgentInvocationPipeline;
import com.bank.agent.governance.runtime.InvocationRequest;
import com.bank.agent.governance.runtime.InvocationResult;

/**
 * 业务接入 AG-UI 的适配接口。治理层负责协议与事件流，业务方只需实现三件事：
 * 把 RunAgentInput 映射成治理管线请求、提供管线执行体、把结果转成 {@link AguiOutcome}。
 *
 * <p>这样所有治理 Hook（输入安全、权限、审计、记忆、指标）仍在管线内执行，
 * AG-UI 只是外层传输协议，不绕过任何治理能力。</p>
 */
public interface AguiAdapter {

    /** 把 AG-UI 输入转成统一治理管线的请求。 */
    InvocationRequest toRequest(RunAgentInput input);

    /** 提供管线中的业务执行体。 */
    AgentInvocationPipeline.InvocationExecutor toExecutor(RunAgentInput input);

    /** 把管线结果转成 AG-UI 展示文本 / HITL 中断 / 状态快照。 */
    AguiOutcome toOutcome(InvocationResult result);
}
