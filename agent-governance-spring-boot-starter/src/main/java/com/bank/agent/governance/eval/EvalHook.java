package com.bank.agent.governance.eval;

/** 评测埋点扩展点：可接入行内评测平台。 */
public interface EvalHook {
    void record(EvalSample sample);
}
