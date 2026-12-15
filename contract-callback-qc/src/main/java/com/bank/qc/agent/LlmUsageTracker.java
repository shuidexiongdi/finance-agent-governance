package com.bank.qc.agent;

import io.agentscope.core.model.ChatUsage;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 真实模型 token 用量追踪器。
 *
 * <p>AgentScope 的 HarnessAgent 经 Reactor 调度，ThreadLocal 无法跨线程传递；
 * 但模型调用与 QcService 解析在同一个 HTTP 请求内完成，且都以转写正文作为唯一标识。
 * 因此以转写正文为 key 记录真实 usage，QcService 解析结果后按同一 key 取出，
 * 写入 InvocationContext.tokens，使审计/评测里的 tokens 来自真实模型而非估算。
 *
 * <p>仅保留最近 MAX_ENTRIES 条，超出后整体清空，避免长驻进程内存泄漏。
 */
@Component
public class LlmUsageTracker {

    private static final int MAX_ENTRIES = 256;
    private final Map<String, ChatUsage> usageByTranscript = new ConcurrentHashMap<>();

    /** 同一请求可能触发多轮模型调用（ReAct），按 transcript 累加真实用量。 */
    public void accumulate(String transcript, ChatUsage usage) {
        if (transcript == null || usage == null) return;
        if (usageByTranscript.size() >= MAX_ENTRIES) usageByTranscript.clear();
        ChatUsage merged = usageByTranscript.get(transcript);
        if (merged == null) {
            usageByTranscript.put(transcript, usage);
        } else {
            usageByTranscript.put(transcript, new ChatUsage(
                    merged.getInputTokens() + usage.getInputTokens(),
                    merged.getOutputTokens() + usage.getOutputTokens(),
                    merged.getReasoningTokens() + usage.getReasoningTokens(),
                    merged.getTime() + usage.getTime()));
        }
    }

    /** 取出并移除，避免同一转写重复消费导致 token 串味。 */
    public ChatUsage consume(String transcript) {
        if (transcript == null) return null;
        return usageByTranscript.remove(transcript);
    }

    public int size() {
        return usageByTranscript.size();
    }
}
