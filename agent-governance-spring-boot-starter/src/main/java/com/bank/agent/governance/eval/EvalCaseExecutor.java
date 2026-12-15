package com.bank.agent.governance.eval;

/**
 * 评测执行器：由场景应用提供，把一条用例送入真实执行管线并返回四维度观测。
 * Starter 不绑定任何具体 Agent 框架，因此执行器是唯一需要业务侧实现的接口。
 */
@FunctionalInterface
public interface EvalCaseExecutor {

    EvalObservation execute(EvalCase evalCase);
}
