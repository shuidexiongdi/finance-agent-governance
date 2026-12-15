package com.bank.qc.audit;

import com.bank.agent.governance.audit.AuditArchiveSink;
import com.bank.agent.governance.audit.AuditEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.harness.agent.transcript.FilesystemTranscriptStore;
import io.agentscope.harness.agent.transcript.TranscriptRef;
import io.agentscope.harness.agent.transcript.TranscriptStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * 审计冷归档：复用 AgentScope 原生 {@link FilesystemTranscriptStore}，不自研分片/压缩/读取逻辑。
 *
 * <p>TranscriptStore 的 {@link TranscriptRef} 天然带 tenant/agent/session 三元组，落盘目录即
 * {@code <root>/<tenant>/<agentId>/<sessionId>/...}，与治理层租户隔离口径一致。事件在
 * {@link com.bank.agent.governance.audit.AuditLogger} 中已脱敏，这里只做 JSON 序列化后追加分片。</p>
 *
 * <p>生产环境把 {@code FilesystemTranscriptStore} 换成 {@code ObjectStoreTranscriptStore} 即可接对象存储，
 * 接口不变；这正是复用现成组件、避免重复造轮子的价值。</p>
 */
public class TranscriptStoreArchiveSink implements AuditArchiveSink {

    private static final Logger log = LoggerFactory.getLogger(TranscriptStoreArchiveSink.class);
    private static final String AGENT_ID = "contract-callback-qc";

    private final TranscriptStore store;
    private final ObjectMapper objectMapper;

    public TranscriptStoreArchiveSink(Path archiveRoot, ObjectMapper objectMapper) {
        this.store = new FilesystemTranscriptStore(archiveRoot);
        // 防御性 clone 并注册 JSR-310：AuditEvent.createdAt 是 Instant，
        // 不能假设调用方传入的 mapper 一定配置了 JavaTimeModule。
        this.objectMapper = objectMapper.copy().findAndRegisterModules();
        log.info("审计冷归档启用 AgentScope FilesystemTranscriptStore root={}", archiveRoot.toAbsolutePath());
    }

    @Override
    public void archive(AuditEvent event, long seq) {
        String tenant = event.getTenantId() == null || event.getTenantId().isBlank() ? "_" : event.getTenantId();
        String session = event.getSessionId() == null || event.getSessionId().isBlank() ? "_" : event.getSessionId();
        TranscriptRef ref = new TranscriptRef(tenant, AGENT_ID, session);
        byte[] payload;
        try {
            payload = objectMapper.writeValueAsBytes(event);
        } catch (Exception e) {
            // event 是简单 POJO，理论上不会失败；防御性兜底
            payload = (event.getAction() + " " + event.getTraceId()).getBytes(StandardCharsets.UTF_8);
        }
        store.appendSegment(ref, seq, seq, "application/json", payload);
    }
}
