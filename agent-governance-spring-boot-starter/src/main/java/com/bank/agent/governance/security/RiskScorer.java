package com.bank.agent.governance.security;

/** 输入风险打分器。默认实现为正则词典，生产可替换为小模型打分。 */
public interface RiskScorer {

    SecurityPolicy.Decision evaluate(String input, SecurityPolicy policy);
}
