package com.bank.agent.governance.agui;

import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.hitl.ApprovalService;
import com.bank.agent.governance.hitl.ApprovalStatus;
import com.bank.agent.governance.runtime.AgentInvocationPipeline;
import com.bank.agent.governance.runtime.InvocationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * AG-UI Run 编排器：把一次治理管线执行映射为符合 AG-UI 规范的事件序列。
 *
 * <p>事件序列（对齐官方 events 规范）：
 * <pre>
 * RUN_STARTED
 *   STEP_STARTED  → governance-pipeline
 *     [业务执行，治理 Hook 全链路在此完成]
 *   STEP_FINISHED
 *   TEXT_MESSAGE_START / CONTENT* / END   （结论文本分块流式）
 *   STATE_SNAPSHOT                        （业务状态 + 治理 trace）
 * RUN_FINISHED(outcome=success | interrupt)
 *
 * 异常路径：RUN_ERROR(message, code)
 * </pre>
 * HITL 中断按 1.0 规范用 RUN_FINISHED 的 outcome.type=interrupt 表达，
 * 而非独立 INTERRUPT 事件；客户端下次 run 传 resume[] 恢复。</p>
 *
 * <p><b>真流式</b>：{@link #run(RunAgentInput, Consumer)} 边执行边把事件推给 sink，
 * 文本按块实时推送（块间可配置延迟），不再等全部执行完才一次性返回。
 * {@link #run(RunAgentInput)} 是收集到 List 的兼容入口，供 JSON 调试端点使用。</p>
 *
 * <p><b>resume 续跑</b>：检测到 input.isResume() 时，先完成审批决策（真实身份过 SoD），
 * APPROVED 后重跑治理管线——审批幂等键命中 APPROVED 会自动放行，产出最终结论；
 * REJECTED 产出明确拒绝态；PENDING/EXPIRED 仍以 interrupt/拒绝态结束。</p>
 */
public class AguiRunner {

    private static final Logger log = LoggerFactory.getLogger(AguiRunner.class);

    /** 文本流式分块大小（字符）默认；演示逐 chunk 推送效果。 */
    private static final int CHUNK_SIZE = 48;

    private final AgentInvocationPipeline pipeline;
    private final AguiAdapter adapter;
    private final int chunkSize;
    private final long chunkDelayMs;
    /** 阶段四-3：resume 续跑所需审批服务；未启用 HITL 时为 null。 */
    private final ApprovalService approvalService;

    /**
     * 挂起时的输入快照：approvalId → 原始 RunAgentInput。
     * AG-UI 客户端 resume 通常只带 approvalId 与 decision、不带原始 messages，
     * 故在此缓存首次输入，续跑时恢复原始转写。生产可替换为分布式存储。
     */
    private final Map<String, RunAgentInput> pendingInputs = new ConcurrentHashMap<>();

    public AguiRunner(AgentInvocationPipeline pipeline, AguiAdapter adapter) {
        this(pipeline, adapter, CHUNK_SIZE, 0, null);
    }

    public AguiRunner(AgentInvocationPipeline pipeline, AguiAdapter adapter, int chunkSize) {
        this(pipeline, adapter, chunkSize, 0, null);
    }

    public AguiRunner(AgentInvocationPipeline pipeline, AguiAdapter adapter,
                      int chunkSize, long chunkDelayMs, ApprovalService approvalService) {
        this.pipeline = pipeline;
        this.adapter = adapter;
        this.chunkSize = chunkSize > 0 ? chunkSize : CHUNK_SIZE;
        this.chunkDelayMs = Math.max(0, chunkDelayMs);
        this.approvalService = approvalService;
    }

    /** 兼容入口：收集全部事件到 List（不施加块间延迟），供 JSON 端点与测试使用。 */
    public List<AguiEvent> run(RunAgentInput input) {
        List<AguiEvent> events = new ArrayList<>();
        doRun(input, events::add, 0);
        return events;
    }

    /** 真流式入口：每产生一个事件立即推给 sink，文本按块实时推送。 */
    public void run(RunAgentInput input, Consumer<AguiEvent> sink) {
        doRun(input, sink, chunkDelayMs);
    }

    private void doRun(RunAgentInput input, Consumer<AguiEvent> sink, long delayMs) {
        String threadId = input.getThreadId() == null || input.getThreadId().isBlank()
                ? "thread-" + UUID.randomUUID() : input.getThreadId();
        String runId = input.getRunId() == null || input.getRunId().isBlank()
                ? "run-" + UUID.randomUUID() : input.getRunId();

        sink.accept(AguiEvent.runStarted(threadId, runId)
                .field("input", Map.of("resume", input.getResume()))
                .meta("governance", true)
                .meta("resume", input.isResume()));

        try {
            if (input.isResume()) {
                doResume(input, sink, delayMs, runId);
                return;
            }
            doFirstRun(input, sink, delayMs, runId);
        } catch (Exception e) {
            log.warn("AG-UI run 失败 threadId={} runId={}", threadId, runId, e);
            sink.accept(AguiEvent.runError(String.valueOf(e.getMessage()),
                    e.getClass().getSimpleName()).meta("threadId", threadId));
        }
    }

    /** 首次执行：走完整治理管线并把结论映射为事件流。 */
    private void doFirstRun(RunAgentInput input, Consumer<AguiEvent> sink,
                            long delayMs, String runId) {
        sink.accept(AguiEvent.stepStarted("governance-pipeline"));
        InvocationResult result = pipeline.invoke(
                adapter.toRequest(input), adapter.toExecutor(input));
        sink.accept(AguiEvent.stepFinished("governance-pipeline")
                .meta("traceId", result.traceId())
                .meta("latencyMs", result.latencyMs())
                .meta("stageTimingsMs", result.stageTimingsMs()));

        if (!result.success() || result.blocked()) {
            // 治理阻断也算正常结束（有明确结论），不抛 RUN_ERROR
            String reason = result.blockReason() == null ? "execution failed" : result.blockReason();
            emitText(sink, delayMs, runId, "请求被治理层阻断：" + reason);
            emitState(sink, result, Map.of());
            sink.accept(AguiEvent.runFinished("success", null,
                    Map.of("decision", "DENIED", "reason", reason,
                            "traceId", result.traceId()))
                    .meta("traceId", result.traceId()));
            return;
        }

        AguiOutcome outcome = adapter.toOutcome(result);
        emitText(sink, delayMs, runId, outcome.text());
        emitState(sink, result, outcome.state());

        if (outcome.interrupted()) {
            // 缓存首次输入，供 resume 时恢复原始转写（客户端 resume 往往不带 messages）
            pendingInputs.put(outcome.approvalId(), input);
            // AG-UI 1.0：HITL 中断在 RUN_FINISHED.outcome 中表达
            Map<String, Object> interrupt = new LinkedHashMap<>();
            interrupt.put("id", outcome.approvalId());
            interrupt.put("type", "approval");
            interrupt.put("prompt", outcome.approvalHint());
            sink.accept(AguiEvent.runFinished("interrupt", List.of(interrupt),
                    Map.of("verdict", "PENDING", "approvalId", outcome.approvalId(),
                            "traceId", result.traceId()))
                    .meta("traceId", result.traceId())
                    .meta("approvalId", outcome.approvalId()));
        } else {
            sink.accept(AguiEvent.runFinished("success", null,
                    Map.of("decision", result.decision(), "traceId", result.traceId()))
                    .meta("traceId", result.traceId()));
        }
    }

    /** resume 续跑：解析审批应答 → 完成决策 → APPROVED 重跑管线产出终态。 */
    private void doResume(RunAgentInput input, Consumer<AguiEvent> sink,
                          long delayMs, String runId) {
        sink.accept(AguiEvent.stepStarted("resume-approval")
                .meta("resumeCount", input.getResume().size()));

        String approvalId = null;
        String requestedDecision = null;
        for (Map<String, Object> item : input.getResume()) {
            if (item == null) continue;
            Object id = firstNonNull(item.get("approvalId"), item.get("id"), item.get("interruptId"));
            Object dec = firstNonNull(item.get("decision"), item.get("status"));
            if (id != null) approvalId = String.valueOf(id);
            if (dec != null) requestedDecision = String.valueOf(dec);
        }

        if (approvalId == null || approvalService == null) {
            sink.accept(AguiEvent.runError(
                    "resume 缺少 approvalId 或审批服务未启用", "RESUME_INVALID"));
            return;
        }
        var request = approvalService.find(approvalId);
        if (request == null) {
            sink.accept(AguiEvent.runError("审批记录不存在: " + approvalId, "APPROVAL_NOT_FOUND"));
            return;
        }

        // 请求带 decision 且仍 PENDING → 用真实身份完成审批（过 SoD + 审计）
        if (requestedDecision != null && request.getStatus() == ApprovalStatus.PENDING) {
            AgentContext ctx = AgentContextHolder.get();
            if (ctx == null) {
                sink.accept(AguiEvent.runError("resume 审批缺少身份上下文", "NO_IDENTITY"));
                return;
            }
            ApprovalStatus decision;
            try {
                decision = ApprovalStatus.valueOf(requestedDecision.toUpperCase());
            } catch (IllegalArgumentException e) {
                sink.accept(AguiEvent.runError("非法审批决策: " + requestedDecision, "BAD_DECISION"));
                return;
            }
            if (decision != ApprovalStatus.APPROVED && decision != ApprovalStatus.REJECTED) {
                sink.accept(AguiEvent.runError("仅允许 APPROVED/REJECTED", "BAD_DECISION"));
                return;
            }
            request = approvalService.decide(approvalId, decision, ctx.userId(), ctx.roles());
        }
        ApprovalStatus status = request.getStatus();
        sink.accept(AguiEvent.stepFinished("resume-approval")
                .meta("approvalId", approvalId)
                .meta("approvalStatus", status.name()));

        Map<String, Object> resumeState = new LinkedHashMap<>();
        resumeState.put("resumedFrom", approvalId);
        resumeState.put("resumeDecision", status.name());

        if (status == ApprovalStatus.APPROVED) {
            // 审批通过 → 重跑治理管线；同一 idemKey 命中 APPROVED，切面自动放行。
            // 关键：审批幂等键含 threadKey(tenant+user+session)，必须用审批单记录的
            // 提交人身份重建上下文重跑，否则 threadKey 不同会重新挂起。
            // 审批人身份已由 decide() 记录在 decidedBy，职责分离不受影响。
            sink.accept(AguiEvent.stepStarted("resume-replay"));
            // 客户端 resume 常不带原始 messages；从挂起快照恢复输入以重放质检
            RunAgentInput replayInput = resolveReplayInput(input, approvalId);
            InvocationResult result = replayWithSubmitterIdentity(replayInput, request);
            pendingInputs.remove(approvalId);
            sink.accept(AguiEvent.stepFinished("resume-replay")
                    .meta("traceId", result.traceId())
                    .meta("latencyMs", result.latencyMs()));

            if (!result.success() || result.blocked()) {
                String reason = result.blockReason() == null ? "replay failed" : result.blockReason();
                emitText(sink, delayMs, runId, "审批已通过，但续跑被治理层阻断：" + reason);
                emitState(sink, result, resumeState);
                sink.accept(AguiEvent.runFinished("success", null,
                        stateWithTrace(resumeState, "DENIED", result.traceId()))
                        .meta("traceId", result.traceId())
                        .meta("approvalId", approvalId));
                return;
            }

            AguiOutcome outcome = adapter.toOutcome(result);
            Map<String, Object> state = new LinkedHashMap<>(outcome.state());
            state.putAll(resumeState);
            emitText(sink, delayMs, runId,
                    "审批已通过，质检结论生效：" + outcome.text());
            emitState(sink, result, state);
            sink.accept(AguiEvent.runFinished("success", null,
                    stateWithTrace(state, result.decision(), result.traceId()))
                    .meta("traceId", result.traceId())
                    .meta("approvalId", approvalId));
            return;
        }

        // REJECTED / PENDING / EXPIRED：不重跑业务，产出明确终态
        String text;
        Map<String, Object> resultFields = new LinkedHashMap<>(resumeState);
        String outcomeType;
        Object interrupts = null;
        if (status == ApprovalStatus.REJECTED) {
            text = "审批已拒绝，质检结论不生效";
            resultFields.put("decision", "REJECTED");
            outcomeType = "success";
        } else if (status == ApprovalStatus.EXPIRED) {
            text = "审批已过期，请重新发起质检";
            resultFields.put("decision", "EXPIRED");
            outcomeType = "success";
        } else {
            text = "审批仍在进行中，等待合规复核";
            resultFields.put("decision", "PENDING");
            outcomeType = "interrupt";
            Map<String, Object> interrupt = new LinkedHashMap<>();
            interrupt.put("id", approvalId);
            interrupt.put("type", "approval");
            interrupt.put("prompt", "请合规角色审批 approvalId=" + approvalId);
            interrupts = List.of(interrupt);
        }
        emitText(sink, delayMs, runId, text);
        sink.accept(AguiEvent.stateSnapshot(resultFields).meta("approvalId", approvalId));
        sink.accept(AguiEvent.runFinished(outcomeType, interrupts, resultFields)
                .meta("approvalId", approvalId));
    }

    /** 恢复重放输入：resume 未带 messages 时用挂起快照。 */
    private RunAgentInput resolveReplayInput(RunAgentInput input, String approvalId) {
        if (input.getMessages() != null && !input.getMessages().isEmpty()
                && !input.lastUserText().isBlank()) {
            return input;
        }
        RunAgentInput cached = pendingInputs.get(approvalId);
        if (cached != null) {
            log.info("resume 使用挂起输入快照 approvalId={} chars={}",
                    approvalId, cached.lastUserText().length());
            // 沿用 resume 的 runId，但保留快照中的 messages 与 threadId
            RunAgentInput merged = new RunAgentInput();
            merged.setThreadId(input.getThreadId() != null ? input.getThreadId() : cached.getThreadId());
            merged.setRunId(input.getRunId());
            merged.setMessages(cached.getMessages());
            Map<String, Object> mergedState = new LinkedHashMap<>(cached.getState());
            // 审批已通过：透传标记给业务适配器，续跑时跳过重复挂起提交
            mergedState.put("agui.resumeApproved", true);
            merged.setState(mergedState);
            return merged;
        }
        // 即使客户端自带 messages（无快照），也要标记审批已通过
        Map<String, Object> state = new LinkedHashMap<>(input.getState());
        state.put("agui.resumeApproved", true);
        input.setState(state);
        return input;
    }

    /**
     * 以审批单记录的提交人身份重跑管线，确保 threadKey 与首次挂起一致、命中审批幂等键。
     * 审批人身份与角色不用于重跑业务，只在 decide() 时用于 SoD 校验与审计。
     */
    private InvocationResult replayWithSubmitterIdentity(RunAgentInput input,
                                                          com.bank.agent.governance.hitl.ApprovalRequest req) {
        AgentContext replayCtx = new AgentContext(
                req.getTenantId(), req.getUserId(), "agui-resume", req.getSessionId(),
                List.of(), req.getScenario(), req.getTraceId());
        AgentContext current = AgentContextHolder.get();
        try {
            AgentContextHolder.set(replayCtx);
            return pipeline.invoke(adapter.toRequest(input), adapter.toExecutor(input));
        } finally {
            if (current != null) AgentContextHolder.set(current);
            else AgentContextHolder.clear();
        }
    }

    private void emitText(Consumer<AguiEvent> sink, long delayMs, String runId, String text) {
        String messageId = "msg-" + runId;
        sink.accept(AguiEvent.textStart(messageId, "assistant"));
        if (text.isEmpty()) {
            sink.accept(AguiEvent.textContent(messageId, ""));
        } else {
            for (int i = 0; i < text.length(); i += chunkSize) {
                sink.accept(AguiEvent.textContent(messageId,
                        text.substring(i, Math.min(text.length(), i + chunkSize))));
                if (delayMs > 0) {
                    try {
                        Thread.sleep(delayMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        sink.accept(AguiEvent.textEnd(messageId));
    }

    private void emitState(Consumer<AguiEvent> sink, InvocationResult result,
                           Map<String, Object> businessState) {
        emitState(sink, result, businessState, null);
    }

    private void emitState(Consumer<AguiEvent> sink, InvocationResult result,
                           Map<String, Object> businessState, String overrideDecision) {
        Map<String, Object> snapshot = new LinkedHashMap<>(businessState);
        snapshot.put("traceId", result.traceId());
        snapshot.put("decision", overrideDecision != null ? overrideDecision : result.decision());
        snapshot.put("latencyMs", result.latencyMs());
        sink.accept(AguiEvent.stateSnapshot(snapshot));
    }

    private Map<String, Object> stateWithTrace(Map<String, Object> base,
                                                String decision, String traceId) {
        Map<String, Object> out = new LinkedHashMap<>(base);
        out.put("decision", decision);
        out.put("traceId", traceId);
        return out;
    }

    private static Object firstNonNull(Object... values) {
        for (Object v : values) if (v != null) return v;
        return null;
    }
}
