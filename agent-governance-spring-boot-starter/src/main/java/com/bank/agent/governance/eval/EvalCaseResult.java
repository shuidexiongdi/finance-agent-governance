package com.bank.agent.governance.eval;

/** 单条用例的评测结果：用例、观测、判定与四维度证据。 */
public record EvalCaseResult(
        EvalCase evalCase,
        EvalObservation observation,
        Judgement judgement) {

    public String caseId() { return evalCase.id(); }
    public String caseName() { return evalCase.name(); }
}
