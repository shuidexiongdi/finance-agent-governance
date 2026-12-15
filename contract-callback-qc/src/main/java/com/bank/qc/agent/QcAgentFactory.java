package com.bank.qc.agent;

import com.bank.agent.governance.audit.AuditArchiveSink;
import com.bank.agent.governance.memory.Tokenizer;
import com.bank.qc.audit.TranscriptStoreArchiveSink;
import com.bank.qc.engine.QcRuleEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.Model;
import io.agentscope.harness.agent.HarnessAgent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import reactor.core.publisher.Mono;

import java.nio.file.Path;
import java.time.Duration;

/**
 * AgentScope Agent 装配：
 * - demo profile：RuleBasedQcModel，零外部依赖；
 * - 非 demo：DashScopeChatModel（qwen-plus），真实大模型质检。
 */
@Configuration
public class QcAgentFactory {

    private static final Logger log = LoggerFactory.getLogger(QcAgentFactory.class);

    /**
     * 精简重复轮子：业务侧已依赖 agentscope-harness，改用其原生 TokenCounterUtil
     * 作为记忆 token 计数器，覆盖 Starter 无 SDK 依赖的 EstimatingTokenizer 兜底实现。
     * Starter 的 {@code @ConditionalOnMissingBean} 会自动让位给本 Bean。
     */
    @Bean
    public Tokenizer agentScopeTokenizer() {
        log.info("记忆 token 计数使用 AgentScope 原生 TokenCounterUtil");
        return new AgentScopeTokenizer();
    }

    /**
     * 审计冷归档复用 AgentScope 原生 TranscriptStore（精简重复轮子）。
     * 在线查询仍走治理层的 JdbcAuditLogRepository，两者互补。
     */
    @Bean
    public AuditArchiveSink auditArchiveSink(
            @Value("${qc.audit.archive-root:/tmp/qc-audit-archive}") String archiveRoot,
            ObjectMapper objectMapper) {
        return new TranscriptStoreArchiveSink(Path.of(archiveRoot), objectMapper);
    }

    @Bean
    @Profile({"demo & !deepseek", "local-qc"})
    public Model ruleBasedModel(QcRuleEngine ruleEngine, ObjectMapper objectMapper) {
        return new RuleBasedQcModel(ruleEngine, objectMapper);
    }

    /** 真实模型：OpenAI 兼容协议接入 deepseek-flash（profile=deepseek）。 */
    @Bean
    @Profile("deepseek")
    public Model deepSeekModel(
            @Value("${qc.deepseek.api-key:${DEEPSEEK_API_KEY:}}") String apiKey,
            @Value("${qc.deepseek.base-url:https://api.deepseek.com}") String baseUrl,
            @Value("${qc.deepseek.model-name:deepseek-flash}") String modelName,
            @Value("${qc.deepseek.max-tokens:4000}") int maxTokens,
            @Value("${qc.deepseek.disable-thinking:true}") boolean disableThinking,
            ObjectMapper objectMapper,
            QcRuleEngine ruleEngine,
            LlmUsageTracker usageTracker) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("profile=deepseek 必须提供 qc.deepseek.api-key 或 DEEPSEEK_API_KEY");
        }
        log.info("使用真实模型 {} 进行质检 baseUrl={} disableThinking={} maxTokens={}",
                modelName, baseUrl, disableThinking, maxTokens);
        return new DeepSeekQcModel(apiKey, baseUrl, modelName, maxTokens,
                disableThinking, objectMapper, ruleEngine, usageTracker);
    }

    @Bean
    @Profile("!demo & !local-qc & !deepseek")
    public Model dashScopeModel(
            @Value("${qc.model.api-key:${DASHSCOPE_API_KEY:}}") String apiKey,
            @Value("${qc.model.name:qwen-plus}") String modelName) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("非 demo 模式必须提供 DASHSCOPE_API_KEY");
        }
        log.info("使用百炼模型 {} 进行质检", modelName);
        return io.agentscope.extensions.model.dashscope.DashScopeChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .stream(false)
                .build();
    }

    /**
     * HarnessAgent 由 Spring 管理生命周期，工作区路径由配置注入。
     * 每个请求通过 RuntimeContext 的 sessionId/userId 做隔离，不共享可变状态。
     */
    @Bean(destroyMethod = "close")
    public HarnessAgent qualityInspectAgent(
            Model model,
            @Value("${qc.workspace:workspaces/quality_inspect}") String workspace) {
        HarnessAgent agent = HarnessAgent.builder()
                .name("contract-callback-qc")
                .description("契约回访转写文本合规质检员")
                .model(model)
                .maxIters(3)
                .workspace(Path.of(workspace))
                .disableShellTool()
                .build();
        log.info("AgentScope HarnessAgent 已初始化 workspace={} model={}",
                workspace, model.getModelName());
        return agent;
    }

    /** 封装同步调用，便于 Service 层使用。 */
    @org.springframework.stereotype.Component
    public static class AgentInvoker {
        private final HarnessAgent agent;

        public AgentInvoker(HarnessAgent agent) {
            this.agent = agent;
        }

        public String call(String prompt, String sessionId, String userId) {
            RuntimeContext ctx = RuntimeContext.builder()
                    .sessionId(sessionId)
                    .userId(userId)
                    .build();
            Msg msg = Msg.builder()
                    .role(io.agentscope.core.message.MsgRole.USER)
                    .content(TextBlock.builder().text(prompt).build())
                    .build();
            Mono<Msg> result = agent.call(msg, ctx);
            Msg reply = result.block(Duration.ofSeconds(60));
            if (reply == null) {
                throw new IllegalStateException("Agent 返回为空");
            }
            return reply.getTextContent();
        }
    }
}
