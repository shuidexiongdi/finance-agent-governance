package com.bank.qc;

import com.bank.agent.governance.audit.AuditEvent;
import com.bank.qc.audit.TranscriptStoreArchiveSink;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.harness.agent.transcript.FilesystemTranscriptStore;
import io.agentscope.harness.agent.transcript.TranscriptRef;
import io.agentscope.harness.agent.transcript.TranscriptStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 精简轮子验证：审计冷归档复用 AgentScope TranscriptStore，租户隔离 + 分片可读。 */
class AuditArchiveSinkTest {

    @TempDir
    Path tempDir;

    @Test
    void archiveWritesTenantScopedReadableSegments() throws Exception {
        TranscriptStoreArchiveSink sink = new TranscriptStoreArchiveSink(tempDir, new ObjectMapper());

        AuditEvent e1 = AuditEvent.of("agent_preflight")
                .tenantId("bank-a").sessionId("sess-1").traceId("t-1").decision("ALLOW");
        AuditEvent e2 = AuditEvent.of("tool_call")
                .tenantId("bank-a").sessionId("sess-1").traceId("t-2").decision("ALLOW");
        AuditEvent other = AuditEvent.of("agent_preflight")
                .tenantId("bank-b").sessionId("sess-1").traceId("t-3").decision("DENY");

        sink.archive(e1, 1L);
        sink.archive(e2, 2L);
        sink.archive(other, 1L);

        TranscriptStore store = new FilesystemTranscriptStore(tempDir);
        TranscriptRef refA = new TranscriptRef("bank-a", "contract-callback-qc", "sess-1");
        TranscriptRef refB = new TranscriptRef("bank-b", "contract-callback-qc", "sess-1");

        List<TranscriptStore.SegmentInfo> segA = store.listSegments(refA);
        List<TranscriptStore.SegmentInfo> segB = store.listSegments(refB);
        assertEquals(2, segA.size(), "bank-a 应有 2 个分片");
        assertEquals(1, segB.size(), "bank-b 应有 1 个分片，租户隔离");

        String first = read(store, segA.get(0).key());
        assertTrue(first.contains("\"action\":\"agent_preflight\""), "分片内容为审计事件 JSON: " + first);
        assertTrue(first.contains("\"traceId\":\"t-1\""));
    }

    private static String read(TranscriptStore store, String key) throws Exception {
        try (InputStream in = store.readSegment(key)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
