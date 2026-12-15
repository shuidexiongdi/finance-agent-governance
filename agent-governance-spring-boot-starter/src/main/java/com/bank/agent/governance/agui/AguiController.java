package com.bank.agent.governance.agui;

import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AG-UI 网关端点（HTTP + SSE 传输）。
 *
 * <p>POST /api/agui/run 接受 RunAgentInput，返回 text/event-stream 事件流。
 * 业务方实现 {@link AguiAdapter} 即可接入，治理管线在 {@link AguiRunner} 内统一执行。</p>
 *
 * <p>真流式：事件在 Runner 内边产生边通过 sink 推送到 SSE，客户端逐帧实时到达。
 * 执行放在独立线程，请求线程复制 {@link AgentContext} 到该线程，避免身份 ThreadLocal 丢失。</p>
 */
@RestController
@RequestMapping("/api/agui")
public class AguiController {

    private static final Logger log = LoggerFactory.getLogger(AguiController.class);
    private static final long SSE_TIMEOUT = 60_000L;

    private final AguiRunner runner;
    private final ObjectMapper objectMapper;
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "agui-sse");
        t.setDaemon(true);
        return t;
    });

    public AguiController(AguiRunner runner, ObjectMapper objectMapper) {
        this.runner = runner;
        this.objectMapper = objectMapper;
    }

    @PostMapping(value = "/run", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter run(@RequestBody RunAgentInput input) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT);
        // 请求线程捕获身份快照；异步线程显式 set/clear，避免 ThreadLocal 丢失。
        AgentContext identity = AgentContextHolder.get();
        executor.submit(() -> {
            try {
                if (identity != null) AgentContextHolder.set(identity);
                runner.run(input, event -> send(emitter, event));
                emitter.complete();
            } catch (Exception e) {
                log.error("AG-UI SSE 推送失败", e);
                emitter.completeWithError(e);
            } finally {
                AgentContextHolder.clear();
            }
        });
        return emitter;
    }

    private void send(SseEmitter emitter, AguiEvent event) {
        try {
            emitter.send(SseEmitter.event()
                    .name("agui")
                    .data(objectMapper.writeValueAsString(event.fields())));
        } catch (IOException e) {
            throw new IllegalStateException("SSE 帧发送失败", e);
        }
    }

    /** 非流式调试端点：直接返回事件数组，便于测试与页面查看。 */
    @PostMapping(value = "/run/json", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> runJson(@RequestBody RunAgentInput input) {
        List<AguiEvent> events = runner.run(input);
        return ResponseEntity.ok(Map.of(
                "eventCount", events.size(),
                "threadId", input.getThreadId(),
                "runId", input.getRunId(),
                "events", events.stream().map(AguiEvent::fields).toList()));
    }

    /** 协议自描述：列出支持的事件类型，供前端能力探测。 */
    @org.springframework.web.bind.annotation.GetMapping("/capabilities")
    public Map<String, Object> capabilities() {
        return Map.of(
                "protocol", "ag-ui",
                "version", "1.0",
                "transport", List.of("sse", "json"),
                "streaming", "true",
                "resume", "true",
                "events", List.of("RUN_STARTED", "RUN_FINISHED", "RUN_ERROR",
                        "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END",
                        "STEP_STARTED", "STEP_FINISHED",
                        "STATE_SNAPSHOT", "STATE_DELTA"),
                "interruptVia", "RUN_FINISHED.outcome.type=interrupt");
    }
}
