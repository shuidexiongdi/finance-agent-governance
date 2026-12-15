package com.bank.qc.agent;

import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.model.QcResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.UUID;

/**
 * 离线规则模型：实现 AgentScope Model 接口，让 HarnessAgent 在无 API key 环境下
 * 仍能完整走 ReAct 执行链路。产出的结构化 JSON 与真实模型 SKILL.md 契约一致。
 * 生产环境通过 @Profile("!demo") 切换到 DashScopeChatModel。
 */
public class RuleBasedQcModel implements Model {

    private static final Logger log = LoggerFactory.getLogger(RuleBasedQcModel.class);

    private final QcRuleEngine ruleEngine;
    private final ObjectMapper objectMapper;

    public RuleBasedQcModel(QcRuleEngine ruleEngine, ObjectMapper objectMapper) {
        this.ruleEngine = ruleEngine;
        this.objectMapper = objectMapper;
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                     GenerateOptions options) {
        String prompt = "";
        for (int i = messages.size() - 1; i >= 0; i--) {
            Msg msg = messages.get(i);
            if (msg.getRole() == MsgRole.USER) {
                prompt = msg.getTextContent() == null ? "" : msg.getTextContent();
                break;
            }
        }
        // 只取标记内的转写正文，避免把提示词中的必检项/禁用词表误判为交谈内容
        String transcript = extractTranscript(prompt);
        // 阶段四-1：从 prompt 的专用标记解析 SkillsHub 下发的生效规则集。
        // 不用 ThreadLocal：AgentScope 内部经 Reactor 调度，ThreadLocal 跨线程会丢失。
        SkillRuleSpec spec = extractSpec(prompt).orElseGet(QcRuleEngine::defaultSpec);
        QcResult result = ruleEngine.inspect(transcript, spec);
        String json;
        try {
            json = objectMapper.writeValueAsString(result);
        } catch (Exception e) {
            throw new IllegalStateException("质检结果序列化失败", e);
        }
        log.debug("规则模型完成质检 verdict={} issues={}", result.getVerdict(), result.getIssues().size());
        return Flux.just(ChatResponse.builder()
                .id(UUID.randomUUID().toString())
                .content(List.of((ContentBlock) TextBlock.builder().text(json).build()))
                .usage(new ChatUsage(transcript.length(), json.length(), 0.0))
                .finishReason("stop")
                .build());
    }

    @Override
    public String getModelName() {
        return "rule-based-qc-model";
    }

    private static String extractTranscript(String prompt) {
        String begin = com.bank.qc.service.QcService.TRANSCRIPT_BEGIN;
        String end = com.bank.qc.service.QcService.TRANSCRIPT_END;
        int b = prompt.indexOf(begin);
        if (b < 0) return prompt; // 兼容旧格式：无标记时按整段处理
        int e = prompt.indexOf(end, b + begin.length());
        if (e < 0) e = prompt.length();
        return prompt.substring(b + begin.length(), e).strip();
    }

    /** 从专用标记中解析 SkillsHub 下发的生效规则集；解析失败时回退默认规则。 */
    private java.util.Optional<SkillRuleSpec> extractSpec(String prompt) {
        String begin = com.bank.qc.service.QcService.SKILL_SPEC_BEGIN;
        String end = com.bank.qc.service.QcService.SKILL_SPEC_END;
        int b = prompt.indexOf(begin);
        if (b < 0) return java.util.Optional.empty();
        int e = prompt.indexOf(end, b + begin.length());
        if (e < 0) return java.util.Optional.empty();
        String json = prompt.substring(b + begin.length(), e).strip();
        try {
            return java.util.Optional.of(objectMapper.readValue(json, SkillRuleSpec.class));
        } catch (Exception ex) {
            log.warn("解析生效技能规则集失败，回退默认规则: {}", ex.getMessage());
            return java.util.Optional.empty();
        }
    }
}
