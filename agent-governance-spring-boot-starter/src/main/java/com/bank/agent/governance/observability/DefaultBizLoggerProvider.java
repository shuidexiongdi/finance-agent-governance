package com.bank.agent.governance.observability;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/** 默认双模输出：人类可读 + 结构化 JSON，自动携带 traceId/spanId。 */
public class DefaultBizLoggerProvider implements BizLoggerProvider {

    private final Logger human;
    private final Logger structured;
    private final ObjectMapper objectMapper;

    public DefaultBizLoggerProvider(String humanLoggerName, String jsonLoggerName,
                                    ObjectMapper objectMapper) {
        this.human = LoggerFactory.getLogger(humanLoggerName);
        this.structured = LoggerFactory.getLogger(jsonLoggerName);
        this.objectMapper = objectMapper;
    }

    @Override
    public void publish(BizEvent event) {
        Map<String, Object> json = toMap(event);
        try {
            structured.info(objectMapper.writeValueAsString(json));
        } catch (JsonProcessingException e) {
            structured.warn("业务事件 JSON 序列化失败 event={}", event.getEvent(), e);
        }
        human.info("[{}] {} layer={} trace={} span={} tenant={} scenario={} latency={}ms success={}",
                event.getEvent(), event.getMessage(), event.getLayer().tag(),
                event.getTraceId(), event.getSpanId(), event.getTenantId(),
                event.getScenario(), event.getLatencyMs(), event.isSuccess());
    }

    private Map<String, Object> toMap(BizEvent event) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("layer", event.getLayer().tag());
        out.put("event", event.getEvent());
        out.put("traceId", event.getTraceId());
        out.put("spanId", event.getSpanId());
        out.put("tenantId", event.getTenantId());
        out.put("userId", event.getUserId());
        out.put("sessionId", event.getSessionId());
        out.put("scenario", event.getScenario());
        out.put("agentId", event.getAgentId());
        out.put("skillId", event.getSkillId());
        out.put("toolName", event.getToolName());
        out.put("latencyMs", event.getLatencyMs());
        out.put("tokens", event.getTokens());
        out.put("success", event.isSuccess());
        out.put("errorCode", event.getErrorCode());
        out.put("message", event.getMessage());
        out.put("createdAt", event.getCreatedAt().toString());
        if (!event.getAttributes().isEmpty()) {
            out.put("attributes", event.getAttributes());
        }
        return out;
    }
}
