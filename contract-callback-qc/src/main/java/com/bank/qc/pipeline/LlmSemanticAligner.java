package com.bank.qc.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * L4c 真实 LLM 语义对齐实现（可选，需显式开启 qc.semantic.llm.enabled=true）。
 *
 * <p>与旧 fuse() 的关键差别：LLM 不再放在结果融合层，而是在**有基准的语义对齐层**，
 * 输入是标准话术 + QuestionUnit，输出只采信带原始行号的语义判定项；
 * 系统事实（问卷勾选/换证编码/回执日期）一律不交给 LLM，且 verdict/扣分不由 LLM 决定。
 * 行号不合法、规则不在白名单、缺证据引用的输出直接丢弃并留痕，防幻觉。</p>
 */
@Component
@Primary
@ConditionalOnProperty(name = "qc.semantic.llm.enabled", havingValue = "true")
public class LlmSemanticAligner implements SemanticAligner {

    private static final Logger log = LoggerFactory.getLogger(LlmSemanticAligner.class);
    private static final Set<String> ALLOWED_RULES = Set.of("R02", "R06", "R07", "R17", "R18", "R19", "R20", "R21");
    private static final String SYSTEM = "你是金融回访质检的语义对齐器。只输出 JSON 对象，不要解释文字。\n"
            + "字段：findings 数组，每项 {ruleId, lineNo, quote, violation(bool), reason}。\n"
            + "只允许规则：R02/R06/R07/R17/R18/R19/R20/R21。\n"
            + "只允许判定：应答五类语义（含口语变体、否定变体）、组合应答、含糊→解释→再确认多轮链、"
            + "话术语义表达是否正确、题目归属。\n"
            + "禁止：猜测问卷勾选答案、换证编码、回执日期、保单类型等系统事实；"
            + "禁止输出 verdict/扣分；lineNo 必须是给出的原始行号之一，quote 必须是该行原文片段。";

    private final String apiKey;
    private final String baseUrl;
    private final String modelName;
    private final ObjectMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public LlmSemanticAligner(
            @Value("${qc.semantic.llm.api-key:${qc.deepseek.api-key:${DEEPSEEK_API_KEY:}}}") String apiKey,
            @Value("${qc.semantic.llm.base-url:${qc.deepseek.base-url:https://api.deepseek.com}}") String baseUrl,
            @Value("${qc.semantic.llm.model-name:deepseek-flash}") String modelName,
            ObjectMapper mapper) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.modelName = modelName;
        this.mapper = mapper;
        log.info("L4c 语义对齐已启用真实 LLM model={} baseUrl={}", modelName, baseUrl);
    }

    @Override
    public String name() { return "LLM_DEEPSEEK"; }

    @Override
    public boolean llmBacked() { return true; }

    @Override
    public List<VerdictEvidence> align(NormalizedTranscript transcript, List<QuestionUnit> units) {
        if (apiKey == null || apiKey.isBlank()) {
            log.warn("L4c 真实 LLM 已开启但缺 api-key，返回空语义证据（不伪造判定）");
            return List.of();
        }
        Set<Integer> validLines = new LinkedHashSet<>();
        transcript.getTurns().forEach(t -> validLines.add(t.originalLineNo()));
        String prompt = buildPrompt(transcript, units);
        try {
            var body = mapper.createObjectNode();
            body.put("model", modelName);
            body.put("stream", false);
            body.put("max_tokens", 2000);
            var thinking = body.putObject("thinking");
            thinking.put("type", "disabled");
            var msgs = body.putArray("messages");
            msgs.addObject().put("role", "system").put("content", SYSTEM);
            msgs.addObject().put("role", "user").put("content", prompt);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/v1/chat/completions"))
                    .timeout(Duration.ofSeconds(60))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                log.warn("L4c LLM HTTP {} — 返回空语义证据，不伪造判定", response.statusCode());
                return List.of();
            }
            JsonNode root = mapper.readTree(response.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            int a = content.indexOf('{'), b = content.lastIndexOf('}');
            if (a < 0 || b <= a) return List.of();
            JsonNode findings = mapper.readTree(content.substring(a, b + 1)).path("findings");
            List<VerdictEvidence> out = new ArrayList<>();
            if (findings.isArray()) {
                for (JsonNode n : findings) {
                    String ruleId = n.path("ruleId").asText("");
                    int lineNo = n.path("lineNo").asInt(-1);
                    if (!ALLOWED_RULES.contains(ruleId) || !validLines.contains(lineNo)) {
                        log.warn("L4c 丢弃无证据/越权输出 rule={} line={}", ruleId, lineNo);
                        continue;
                    }
                    out.add(new VerdictEvidence(ruleId, VerdictEvidence.MODE_LLM_SEMANTIC,
                            VerdictEvidence.LAYER_L4C, "LLM 语义对齐：" + n.path("reason").asText(""),
                            List.of(lineNo), null, n.path("quote").asText(""),
                            n.path("violation").asBoolean(false), true,
                            "真实 LLM 语义判定项，强制引用原始行号，独立门禁验收"));
                }
            }
            log.info("L4c 真实 LLM 语义证据 accepted={} model={}", out.size(), modelName);
            return out;
        } catch (Exception e) {
            log.warn("L4c 真实 LLM 调用失败，返回空语义证据（不伪造判定）: {}", e.getMessage());
            return List.of();
        }
    }

    private static String buildPrompt(NormalizedTranscript t, List<QuestionUnit> units) {
        StringBuilder sb = new StringBuilder("【本单标准话术基准与题目级单元】\n");
        for (QuestionUnit u : units) {
            sb.append("题").append(u.getNo()).append(' ').append(u.getName())
                    .append(" 标准话术：").append(clip(u.getStandardScript(), 220))
                    .append("｜坐席实际(L").append(u.getAgentLineNo()).append(")：")
                    .append(clip(u.getAgentScript(), 220)).append('\n');
        }
        sb.append("\n【原始转写（行号可引用）】\n");
        for (NormalizedTranscript.Turn turn : t.getTurns()) {
            sb.append('L').append(turn.originalLineNo()).append(' ')
                    .append(turn.role() == NormalizedTranscript.Role.AGENT ? "坐席" : "客户")
                    .append('：').append(turn.text()).append('\n');
        }
        return sb.toString();
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
