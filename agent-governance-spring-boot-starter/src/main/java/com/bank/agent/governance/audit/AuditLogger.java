package com.bank.agent.governance.audit;

import com.bank.agent.governance.config.GovernanceProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * 审计门面：结构化 JSON 输出 + 落库双通道。
 * 敏感字段只存摘要/脱敏值，不存明文。
 */
public class AuditLogger {

    private static final Logger STRUCTURED = LoggerFactory.getLogger("agent.audit");

    private static final Pattern ID_CARD = Pattern.compile("(?<=\\D|^)\\d{17}[0-9Xx](?=\\D|$)");
    private static final Pattern BANK_CARD = Pattern.compile("(?<=\\D|^)\\d{16,19}(?=\\D|$)");

    private final GovernanceProperties props;
    private final AuditLogRepository repository;
    private final ObjectMapper objectMapper;
    private final AuditArchiveSink archiveSink;
    /** 每租户+会话的归档序号，供 TranscriptStore 分片递增。 */
    private final ConcurrentHashMap<String, AtomicLong> archiveSeq = new ConcurrentHashMap<>();

    public AuditLogger(GovernanceProperties props,
                       AuditLogRepository repository,
                       ObjectMapper objectMapper) {
        this(props, repository, objectMapper, null);
    }

    public AuditLogger(GovernanceProperties props,
                       AuditLogRepository repository,
                       ObjectMapper objectMapper,
                       AuditArchiveSink archiveSink) {
        this.props = props;
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.archiveSink = archiveSink;
    }

    public void record(AuditEvent event) {
        if (!props.getAudit().isEnabled()) {
            return;
        }
        fillFromMdc(event);
        if (props.getAudit().isMaskPii()) {
            event.argsDigest(mask(event.getArgsDigest()));
            event.resultDigest(mask(event.getResultDigest()));
            event.decisionPath(mask(event.getDecisionPath()));
        }
        if (props.getAudit().isStructuredLog()) {
            try {
                STRUCTURED.info(objectMapper.writeValueAsString(event));
            } catch (JsonProcessingException e) {
                STRUCTURED.warn("审计事件 JSON 序列化失败", e);
            }
        }
        try {
            repository.insert(event);
        } catch (Exception e) {
            // 审计失败必须可见；生产应接告警，且关键链路应 fail-closed
            STRUCTURED.error("审计落库失败 action={} traceId={}", event.getAction(), event.getTraceId(), e);
        }
        archive(event);
    }

    /** 冷归档：可选通道，异常隔离，绝不影响主审计链路。 */
    private void archive(AuditEvent event) {
        if (archiveSink == null) return;
        try {
            String key = (event.getTenantId() == null ? "_" : event.getTenantId())
                    + "/" + (event.getSessionId() == null ? "_" : event.getSessionId());
            long seq = archiveSeq.computeIfAbsent(key, k -> new AtomicLong()).incrementAndGet();
            archiveSink.archive(event, seq);
        } catch (Exception e) {
            STRUCTURED.error("审计冷归档失败 action={} traceId={}", event.getAction(), event.getTraceId(), e);
        }
    }

    /** 生成参数/结果摘要，避免明文落库。 */
    public static String digest(String value) {
        if (value == null) {
            return null;
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void fillFromMdc(AuditEvent event) {
        if (event.getTraceId() == null) event.traceId(MDC.get("traceId"));
        if (event.getTenantId() == null) event.tenantId(MDC.get("tenantId"));
        if (event.getUserId() == null) event.userId(MDC.get("userId"));
        if (event.getChannel() == null) event.channel(MDC.get("channel"));
        if (event.getSessionId() == null) event.sessionId(MDC.get("sessionId"));
        if (event.getIntentId() == null) event.intentId(MDC.get("intentId"));
        if (event.getSkillId() == null) event.skillId(MDC.get("skillId"));
    }

    private static String mask(String value) {
        if (value == null) {
            return null;
        }
        String masked = ID_CARD.matcher(value).replaceAll(m -> keepEdges(m.group(), 4, 4));
        return BANK_CARD.matcher(masked).replaceAll(m -> keepEdges(m.group(), 4, 4));
    }

    private static String keepEdges(String s, int head, int tail) {
        if (s.length() <= head + tail) {
            return "*".repeat(s.length());
        }
        return s.substring(0, head) + "*".repeat(s.length() - head - tail)
                + s.substring(s.length() - tail);
    }
}
