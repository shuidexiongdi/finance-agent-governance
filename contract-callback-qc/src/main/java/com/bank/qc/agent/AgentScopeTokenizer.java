package com.bank.qc.agent;

import com.bank.agent.governance.memory.Tokenizer;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.harness.agent.memory.compaction.TokenCounterUtil;

import java.util.List;

/**
 * 基于 AgentScope 原生 {@link TokenCounterUtil} 的 Tokenizer（精简重复轮子）。
 *
 * <p>治理层 {@link Tokenizer} 是 SDK 无关的可插拔接口，默认实现 EstimatingTokenizer
 * 用字符估算（CJK 约 1.5 token/字）。本工程已依赖 agentscope-harness，因此改用其
 * 原生 token 计数器，使记忆预算裁剪与 AgentScope 自身记忆压缩使用同一口径，避免
 * 两套实现漂移。</p>
 *
 * <p>关键：TokenCounterUtil 唯一公开入口是 {@code calculateToken(List<Msg>)}，内部
 * 对每条消息加固定 MESSAGE_OVERHEAD(5) + role 名 token。为保持 {@link Tokenizer#count(String)}
 * "统计一段纯文本 token 数"的语义，这里构造一条只含目标文本的消息，再减去同结构空消息
 * 的 baseline，得到纯文本增量。baseline 动态计算，AgentScope 未来调整开销常量也不会漂移。</p>
 */
public class AgentScopeTokenizer implements Tokenizer {

    private final int baseline;

    public AgentScopeTokenizer() {
        this.baseline = TokenCounterUtil.calculateToken(List.of(msg("")));
    }

    @Override
    public int count(String text) {
        if (text == null || text.isEmpty()) return 0;
        int withText = TokenCounterUtil.calculateToken(List.of(msg(text)));
        return Math.max(0, withText - baseline);
    }

    private static Msg msg(String text) {
        return Msg.builder().role(MsgRole.USER).textContent(text).build();
    }
}
