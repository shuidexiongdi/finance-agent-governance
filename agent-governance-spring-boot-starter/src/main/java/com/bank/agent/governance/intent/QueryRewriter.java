package com.bank.agent.governance.intent;

/**
 * 问题改写扩展点：做同义词归一、口语转标准问法、脱敏后改写等。
 */
public interface QueryRewriter {
    String rewrite(String query);
}
