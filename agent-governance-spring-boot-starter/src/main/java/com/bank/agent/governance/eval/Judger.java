package com.bank.agent.governance.eval;

/** 判定器：按用例期望比对真实观测，输出判定与依据。 */
public interface Judger {

    String name();

    Judgement judge(EvalCase evalCase, EvalObservation observation);
}
