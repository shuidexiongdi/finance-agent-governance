package com.bank.agent.governance.memory;

/**
 * 默认 token 计数器：无外部模型依赖的保守估算（CJK 约 1.5 token/字，其余约 4 字符/token）。
 * 复用 {@link MemoryMessage#estimateTokens(String)}，保证与写入记忆时落库的 tokens 口径一致。
 *
 * <p>生产环境接入真实模型时，注入自定义 Tokenizer Bean 覆盖即可（@ConditionalOnMissingBean）。</p>
 */
public class EstimatingTokenizer implements Tokenizer {

    @Override
    public int count(String text) {
        return (int) MemoryMessage.estimateTokens(text);
    }
}
