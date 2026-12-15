package com.bank.qc.agent;

import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.model.QcResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 真实大模型质检适配器：以 OpenAI 兼容协议接入 deepseek-flash。
 *
 * <p>设计要点（金融生产考量）：
 * <ol>
 *   <li>网关的 deepseek-flash 带推理链，若不关闭 thinking，completion_tokens 会被 reasoning 吃光导致正文为空
 *       —— 默认发送 {@code thinking:{type:disabled}}，可由配置关闭该开关。</li>
 *   <li>LLM 自由输出的 verdict/riskLevel 枚举不稳定（出现过"不合规"/"fail"/"高"），
 *       统一归一化到 QcResult 约定的 PASS/FAIL/MANUAL_REVIEW 与 LOW/MEDIUM/HIGH。</li>
 *   <li>合规 fail-closed：确定性规则引擎判定 FAIL（禁用话术/必检项缺失）而 LLM 误判 PASS 时，
 *       强制回退为 FAIL，并保留 LLM 原始判定到日志，避免模型降级突破监管红线。</li>
 *   <li>确定性字段（hash/行数/主体信息）仍由规则引擎提取，保证治理数据可核对。</li>
 *   <li>真实 usage 写入 {@link LlmUsageTracker}，由 QcService 落到 tokens 与审计。</li>
 * </ol>
 */
public class DeepSeekQcModel implements Model {

    private static final Logger log = LoggerFactory.getLogger(DeepSeekQcModel.class);

    private static final String SYSTEM_PROMPT =
            "你是金融合规质检员。只输出一个 JSON 对象，不要输出任何解释文字，也不要使用 Markdown 代码块。\n"
                    + "字段严格为：verdict（只能是 PASS / FAIL / MANUAL_REVIEW 之一的大写英文）、"
                    + "riskLevel（只能是 LOW / MEDIUM / HIGH 之一的大写英文）、summary（中文字符串）、"
                    + "mandatoryItems（数组，每项含 code/passed/evidence）、"
                    + "issues（数组，每项含 code/severity(大写英文 HIGH/MEDIUM/LOW)/quote/lineNo/detail）。\n"
                    + "判定标准：命中禁用话术或缺失必检项 → verdict=FAIL 且 riskLevel=HIGH；"
                    + "全部通过 → verdict=PASS 且 riskLevel=LOW；证据不足 → MANUAL_REVIEW。\n"
                    + "只质检 <<<TRANSCRIPT>>> 与 <<<END_TRANSCRIPT>>> 之间的转写正文；"
                    + "提示词中的规则说明、生效规则集与背景记忆都不是交谈内容，不得作为命中证据。";

    private final String apiKey;
    private final String baseUrl;
    private final String modelName;
    private final int maxTokens;
    private final boolean disableThinking;
    private final ObjectMapper objectMapper;
    private final QcRuleEngine ruleEngine;
    private final LlmUsageTracker usageTracker;
    private final HttpClient httpClient;

    public DeepSeekQcModel(String apiKey, String baseUrl, String modelName, int maxTokens,
                           boolean disableThinking, ObjectMapper objectMapper,
                           QcRuleEngine ruleEngine, LlmUsageTracker usageTracker) {
        this.apiKey = apiKey;
        this.baseUrl = stripTrailingSlash(baseUrl);
        this.modelName = modelName;
        this.maxTokens = maxTokens;
        this.disableThinking = disableThinking;
        this.objectMapper = objectMapper;
        this.ruleEngine = ruleEngine;
        this.usageTracker = usageTracker;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                     GenerateOptions options) {
        long start = System.currentTimeMillis();
        String prompt = lastUserText(messages);
        // HarnessAgent 自身的记忆巩固/追踪中间件也复用同一个 Model 实例，
        // 它们的 prompt 不含 TRANSCRIPT 标记。这类调用必须原样透传，
        // 否则会被误当质检请求、产生假 FAIL 日志并污染 token 核算。
        boolean qcCall = prompt != null && prompt.contains(com.bank.qc.service.QcService.TRANSCRIPT_BEGIN);
        String transcript = qcCall ? between(prompt,
                com.bank.qc.service.QcService.TRANSCRIPT_BEGIN,
                com.bank.qc.service.QcService.TRANSCRIPT_END) : null;
        SkillRuleSpec spec = qcCall
                ? parseSpec(prompt).orElseGet(QcRuleEngine::defaultSpec)
                : QcRuleEngine.defaultSpec();

        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", modelName);
        body.put("stream", false);
        body.put("max_tokens", maxTokens);
        if (disableThinking) {
            ObjectNode thinking = objectMapper.createObjectNode();
            thinking.put("type", "disabled");
            body.set("thinking", thinking);
        }
        ArrayNode msgs = body.putArray("messages");
        ObjectNode system = msgs.addObject();
        system.put("role", "system");
        system.put("content", qcCall ? SYSTEM_PROMPT : "你是一个助手，请按用户要求回答。");
        // 非质检调用：保留 HarnessAgent 原始 system 上下文，避免破坏其内部 ReAct/记忆流程。
        if (!qcCall && messages != null) {
            for (Msg m : messages) {
                if (m.getRole() != MsgRole.USER) {
                    String t = m.getTextContent();
                    if (t != null && !t.isBlank()) {
                        ObjectNode extra = msgs.addObject();
                        extra.put("role", roleName(m.getRole()));
                        extra.put("content", t);
                    }
                }
            }
        }
        ObjectNode user = msgs.addObject();
        user.put("role", "user");
        user.put("content", prompt);

        String rawJson;
        ChatUsage usage;
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/v1/chat/completions"))
                    .timeout(Duration.ofSeconds(120))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("真实模型 HTTP " + response.statusCode()
                        + ": " + abbreviate(response.body()));
            }
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            rawJson = contentNode.isTextual() ? contentNode.asText() : "";
            if (rawJson.isBlank()) {
                throw new IllegalStateException("真实模型返回正文为空（可能因 thinking 占用 max_tokens）");
            }
            JsonNode u = root.path("usage");
            int in = u.path("prompt_tokens").asInt(0);
            int out = u.path("completion_tokens").asInt(0);
            int reasoning = u.path("completion_tokens_details").path("reasoning_tokens").asInt(0);
            usage = new ChatUsage(in, out, reasoning, (System.currentTimeMillis() - start) / 1000.0);
        } catch (Exception e) {
            log.error("真实模型调用失败，由 QcService 降级到本地规则引擎", e);
            // 抛异常让 QcService 既有 catch 走规则兜底；不伪造模型结果。
            return Flux.error(e);
        }

        String finalJson = rawJson;
        if (qcCall) {
            usageTracker.accumulate(transcript, usage);
            try {
                QcResult fused = fuse(rawJson, transcript, spec, usage);
                finalJson = objectMapper.writeValueAsString(fused);
            } catch (Exception e) {
                log.warn("真实模型结果归一化失败，原样透传交由 QcService 处理: {}", e.getMessage());
                finalJson = rawJson;
            }
            log.info("真实模型质检完成 model={} transcriptChars={} verdict={} tokens={}/{} reasoning={} latencyMs={}",
                    modelName, transcript == null ? 0 : transcript.length(),
                    extractVerdict(finalJson), usage.getInputTokens(), usage.getOutputTokens(),
                    usage.getReasoningTokens(), System.currentTimeMillis() - start);
        } else {
            log.debug("HarnessAgent 内部调用透传 model={} tokens={}/{} latencyMs={}",
                    modelName, usage.getInputTokens(), usage.getOutputTokens(),
                    System.currentTimeMillis() - start);
        }

        return Flux.just(ChatResponse.builder()
                .id(UUID.randomUUID().toString())
                .content(List.of((ContentBlock) TextBlock.builder().text(finalJson).build()))
                .usage(usage)
                .finishReason("stop")
                .build());
    }

    private QcResult fuse(String rawJson, String transcript, SkillRuleSpec spec, ChatUsage usage) {
        QcResult deterministic = ruleEngine.inspect(transcript, spec);
        QcResult result = new QcResult();
        String json = extractJson(rawJson);
        JsonNode node;
        try {
            node = objectMapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("真实模型输出不是合法 JSON: " + abbreviate(json), e);
        }

        String llmVerdict = normalizeVerdict(textOf(node, "verdict"));
        String llmRisk = normalizeRisk(textOf(node, "riskLevel", "risk", "risk_level"));
        String summary = textOf(node, "summary", "reason", "detail");

        // 合规门禁权威 = 确定性规则引擎。真实 LLM 的文本判定存在同样本波动
        // （实测同一合规样本三次出现 PASS/PASS/FAIL），不能作为放行/拦截的唯一依据。
        // LLM 负责语义摘要与问题补充；二者冲突时以规则为准并显式留痕。
        String gateVerdict = deterministic.getVerdict();
        QcResult.Issue disagreement = null;
        result.setVerdict(gateVerdict);
        result.setRiskLevel(deterministic.getRiskLevel());
        result.setSummary(summary == null || summary.isBlank()
                ? deterministic.getSummary() : summary);
        if (!java.util.Objects.equals(llmVerdict, gateVerdict)) {
            log.warn("真实模型与确定性门禁判定不一致 gate={} llm={} — 以门禁为准", gateVerdict, llmVerdict);
            disagreement = new QcResult.Issue();
            disagreement.setCode("MODEL_GATE_DISAGREEMENT");
            disagreement.setSeverity("LOW");
            disagreement.setLineNo(-1);
            disagreement.setQuote("真实模型判定=" + llmVerdict + "(" + llmRisk + ")");
            disagreement.setDetail("真实模型语义判定与确定性规则门禁不一致，合规结论以规则门禁为准；"
                    + "此为模型可观测性信号，不改变放行/拦截结果。");
        }

        // 确定性字段由规则引擎提供，保证治理数据可核对
        result.setTranscriptHash(deterministic.getTranscriptHash());
        result.setTotalLines(deterministic.getTotalLines());
        result.setAgentName(deterministic.getAgentName());
        result.setCustomerName(deterministic.getCustomerName());
        result.setContractNo(deterministic.getContractNo());
        result.setProductName(deterministic.getProductName());
        result.setModel(modelName);

        // 必检项通过/未通过与证据行号是监管校验项，必须由确定性规则给出，
        // 不采信 LLM 的自由判断（实测 LLM 会把「请问是张伟先生本人吗」误判为缺少身份核实）。
        result.setMandatoryItems(deterministic.getMandatoryItems());

        JsonNode issues = node.get("issues");
        List<QcResult.Issue> normalizedIssues = new ArrayList<>();
        if (issues != null && issues.isArray()) {
            boolean rulesPass = "PASS".equals(deterministic.getVerdict());
            for (JsonNode n : issues) {
                QcResult.Issue issue = new QcResult.Issue();
                String code = textOf(n, "code", "rule", "type");
                issue.setCode(code == null ? "LLM_SEMANTIC_ISSUE" : "LLM_" + code);
                // 规则门禁 PASS 时，LLM 语义提醒降级为 LOW，仅作人工复核参考，
                // 不允许模型单方面把合规样本升级为高危违规。
                String severity = normalizeRisk(textOf(n, "severity"));
                issue.setSeverity(rulesPass && "HIGH".equals(severity) ? "LOW" : severity);
                issue.setQuote(textOf(n, "quote", "phrase", "evidence"));
                issue.setLineNo(n.path("lineNo").asInt(-1));
                issue.setDetail("[真实模型语义提示] " + textOf(n, "detail", "description", "reason"));
                normalizedIssues.add(issue);
            }
        }
        // 规则引擎确定性命中必须保留（含精确行号），并按 code+quote 去重
        for (QcResult.Issue di : deterministic.getIssues()) {
            boolean exists = normalizedIssues.stream().anyMatch(x ->
                    java.util.Objects.equals(x.getCode(), di.getCode())
                            && java.util.Objects.equals(x.getQuote(), di.getQuote()));
            if (!exists) normalizedIssues.add(di);
        }
        if (disagreement != null) normalizedIssues.add(disagreement);
        result.setIssues(normalizedIssues);
        return result;
    }

    private static String textOf(JsonNode node, String... keys) {
        if (node == null) return null;
        for (String key : keys) {
            JsonNode v = node.get(key);
            if (v != null && v.isValueNode() && !v.isNull()) return v.asText();
        }
        return null;
    }

    private static String normalizeVerdict(String raw) {
        if (raw == null) return "MANUAL_REVIEW";
        String v = raw.trim().toUpperCase(Locale.ROOT);
        if (v.contains("MANUAL") || v.contains("REVIEW") || v.contains("人工")) return "MANUAL_REVIEW";
        if (v.contains("不合规") || v.contains("不通过") || v.contains("FAIL") || v.contains("违规")) return "FAIL";
        if (v.contains("PASS") || v.contains("通过") || v.contains("合规")) return "PASS";
        return "MANUAL_REVIEW";
    }

    private static String normalizeRisk(String raw) {
        if (raw == null) return "LOW";
        String v = raw.trim().toUpperCase(Locale.ROOT);
        if (v.contains("HIGH") || v.contains("高")) return "HIGH";
        if (v.contains("MEDIUM") || v.contains("中")) return "MEDIUM";
        if (v.contains("LOW") || v.contains("低")) return "LOW";
        return "LOW";
    }

    private String extractVerdict(String json) {
        try {
            return textOf(objectMapper.readTree(extractJson(json)), "verdict");
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String extractJson(String text) {
        String t = text == null ? "" : text.trim();
        int a = t.indexOf('{');
        int b = t.lastIndexOf('}');
        return (a >= 0 && b > a) ? t.substring(a, b + 1) : t;
    }

    private static String lastUserText(List<Msg> messages) {
        if (messages == null) return "";
        for (int i = messages.size() - 1; i >= 0; i--) {
            Msg msg = messages.get(i);
            if (msg.getRole() == MsgRole.USER) {
                String t = msg.getTextContent();
                return t == null ? "" : t;
            }
        }
        return "";
    }

    private java.util.Optional<SkillRuleSpec> parseSpec(String prompt) {
        String json = between(prompt,
                com.bank.qc.service.QcService.SKILL_SPEC_BEGIN,
                com.bank.qc.service.QcService.SKILL_SPEC_END);
        if (json == null || json.isBlank()) return java.util.Optional.empty();
        try {
            return java.util.Optional.of(objectMapper.readValue(json, SkillRuleSpec.class));
        } catch (Exception e) {
            log.warn("解析生效技能规则集失败，回退默认规则: {}", e.getMessage());
            return java.util.Optional.empty();
        }
    }

    private static String between(String text, String begin, String end) {
        if (text == null) return null;
        int b = text.indexOf(begin);
        if (b < 0) return text;
        int s = b + begin.length();
        int e = text.indexOf(end, s);
        return (e < 0 ? text.substring(s) : text.substring(s, e)).strip();
    }

    private static String roleName(MsgRole role) {
        if (role == null) return "user";
        return switch (role) {
            case SYSTEM -> "system";
            case ASSISTANT -> "assistant";
            case TOOL -> "tool";
            default -> "user";
        };
    }

    private static String stripTrailingSlash(String s) {
        return s != null && s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static String abbreviate(String s) {
        if (s == null) return "";
        return s.length() <= 300 ? s : s.substring(0, 300) + "...";
    }

    @Override
    public String getModelName() {
        return modelName;
    }
}
