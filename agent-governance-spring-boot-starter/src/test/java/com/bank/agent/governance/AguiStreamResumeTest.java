package com.bank.agent.governance;

import com.bank.agent.governance.agui.AguiAdapter;
import com.bank.agent.governance.agui.AguiEvent;
import com.bank.agent.governance.agui.AguiOutcome;
import com.bank.agent.governance.agui.AguiRunner;
import com.bank.agent.governance.agui.RunAgentInput;
import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.hitl.ApprovalRequest;
import com.bank.agent.governance.hitl.ApprovalService;
import com.bank.agent.governance.hitl.ApprovalStatus;
import com.bank.agent.governance.runtime.AgentInvocationPipeline;
import com.bank.agent.governance.runtime.InvocationResult;
import com.bank.agent.governance.runtime.InvocationRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** AG-UI 真流式 + resume 审批续跑单测。 */
class AguiStreamResumeTest {

    @AfterEach
    void clearContext() { AgentContextHolder.clear(); }

    private AgentInvocationPipeline passthrough() {
        return new AgentInvocationPipeline(List.of(), null, new GovernanceProperties());
    }

    private RunAgentInput input(String text) {
        RunAgentInput in = new RunAgentInput();
        in.setThreadId("t-1");
        in.setRunId("r-1");
        in.setMessages(List.of(new RunAgentInput.Message("m1", "user", text)));
        return in;
    }

    private AguiAdapter adapter(String verdict, AtomicInteger execCount) {
        return new AguiAdapter() {
            public InvocationRequest toRequest(RunAgentInput in) {
                return InvocationRequest.builder().build();
            }
            public AgentInvocationPipeline.InvocationExecutor toExecutor(RunAgentInput in) {
                return ctx -> {
                    execCount.incrementAndGet();
                    return "result-" + verdict;
                };
            }
            public AguiOutcome toOutcome(InvocationResult r) {
                return new AguiOutcome("质检结论=" + verdict, null, null,
                        Map.of("verdict", verdict));
            }
        };
    }

    private ApprovalRequest approval(String id, ApprovalStatus status) {
        ApprovalRequest req = new ApprovalRequest();
        req.setId(id);
        req.setStatus(status);
        req.setUserId("submitter");
        req.setExpiresAt(Instant.now().plusSeconds(300));
        return req;
    }

    /** 用匿名子类覆盖 find/decide，避免依赖 Redis；记录 decide 调用。 */
    private ApprovalService approvalService(ApprovalRequest request,
                                            AtomicReference<ApprovalStatus> decided) {
        return new ApprovalService(new GovernanceProperties(), null, null, null) {
            @Override
            public ApprovalRequest find(String approvalId) { return request; }

            @Override
            public ApprovalRequest decide(String approvalId, ApprovalStatus decision,
                                          String approver, List<String> roles) {
                decided.set(decision);
                request.setStatus(decision);
                return request;
            }
        };
    }

    /** 流式：业务执行期间，前置事件必须已经推送给 sink（而非全部算完才推）。 */
    @Test
    void streamingPushesEventsBeforeBusinessExecutionCompletes() {
        AtomicInteger exec = new AtomicInteger();
        List<String> seenAtExec = new ArrayList<>();
        List<String> sinkTypes = new ArrayList<>();
        AguiAdapter blocking = new AguiAdapter() {
            public InvocationRequest toRequest(RunAgentInput in) {
                return InvocationRequest.builder().build();
            }
            public AgentInvocationPipeline.InvocationExecutor toExecutor(RunAgentInput in) {
                return ctx -> {
                    // 业务执行开始时，断言前置事件已推送
                    seenAtExec.addAll(sinkTypes);
                    exec.incrementAndGet();
                    return "ok";
                };
            }
            public AguiOutcome toOutcome(InvocationResult r) {
                return new AguiOutcome("结论", null, null, Map.of());
            }
        };
        AguiRunner runner = new AguiRunner(passthrough(), blocking, 4, 0, null);
        // 用可变引用捕获：在 sink 里记录类型
        List<String> collected = new ArrayList<>();
        Consumer<AguiEvent> sink = e -> { sinkTypes.add(e.type()); collected.add(e.type()); };
        runner.run(input("合规回访文本较长用于分块"), sink);
        assertTrue(seenAtExec.contains("RUN_STARTED"), "业务执行前 RUN_STARTED 应已推送");
        assertTrue(seenAtExec.contains("STEP_STARTED"), "业务执行前 STEP_STARTED 应已推送");
        assertEquals(1, exec.get());
        assertTrue(collected.contains("TEXT_MESSAGE_CONTENT"));
        assertEquals("RUN_FINISHED", collected.get(collected.size() - 1));
    }

    /** resume + APPROVED：完成审批后重跑管线，产出"结论生效"终态。 */
    @Test
    void resumeApprovedReplaysPipelineAndProducesFinalVerdict() {
        AtomicInteger exec = new AtomicInteger();
        AtomicReference<ApprovalStatus> decided = new AtomicReference<>();
        ApprovalRequest req = approval("apr-1", ApprovalStatus.PENDING);
        AguiRunner runner = new AguiRunner(passthrough(), adapter("FAIL", exec),
                8, 0, approvalService(req, decided));

        AgentContextHolder.set(new AgentContext("bank-a", "approver", "web", "s1",
                List.of("COMPLIANCE"), "trace-1"));
        RunAgentInput in = input("违规回访转写");
        in.setResume(List.of(Map.of("approvalId", "apr-1", "decision", "APPROVED")));

        List<AguiEvent> events = new ArrayList<>();
        runner.run(in, events::add);

        assertEquals(ApprovalStatus.APPROVED, decided.get(), "应完成审批决策");
        assertEquals(1, exec.get(), "审批通过后应重跑一次管线");
        List<String> types = events.stream().map(AguiEvent::type).toList();
        assertTrue(types.contains("STEP_STARTED"), "应含重跑步骤");
        Map<String, Object> last = events.get(events.size() - 1).fields();
        assertEquals("RUN_FINISHED", last.get("type"));
        @SuppressWarnings("unchecked")
        Map<String, Object> outcome = (Map<String, Object>) last.get("outcome");
        assertEquals("success", outcome.get("type"));
        String text = String.join("", events.stream()
                .filter(e -> "TEXT_MESSAGE_CONTENT".equals(e.type()))
                .map(e -> String.valueOf(e.fields().get("delta"))).toList());
        assertTrue(text.contains("审批已通过"), text);
        assertTrue(text.contains("质检结论=FAIL"), text);
    }

    /** resume + REJECTED：不重跑业务，产出明确拒绝终态。 */
    @Test
    void resumeRejectedProducesRejectedStateWithoutReplay() {
        AtomicInteger exec = new AtomicInteger();
        AtomicReference<ApprovalStatus> decided = new AtomicReference<>();
        ApprovalRequest req = approval("apr-2", ApprovalStatus.PENDING);
        AguiRunner runner = new AguiRunner(passthrough(), adapter("FAIL", exec),
                8, 0, approvalService(req, decided));

        AgentContextHolder.set(new AgentContext("bank-a", "approver", "web", "s1",
                List.of("COMPLIANCE"), "trace-2"));
        RunAgentInput in = input("违规回访转写");
        in.setResume(List.of(Map.of("approvalId", "apr-2", "decision", "REJECTED")));

        List<AguiEvent> events = new ArrayList<>();
        runner.run(in, events::add);

        assertEquals(ApprovalStatus.REJECTED, decided.get());
        assertEquals(0, exec.get(), "拒绝时不应重跑业务管线");
        Map<String, Object> last = events.get(events.size() - 1).fields();
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) last.get("result");
        assertEquals("REJECTED", result.get("decision"));
        String text = String.join("", events.stream()
                .filter(e -> "TEXT_MESSAGE_CONTENT".equals(e.type()))
                .map(e -> String.valueOf(e.fields().get("delta"))).toList());
        assertTrue(text.contains("审批已拒绝"), text);
    }

    /** resume 未带 messages 时，从挂起快照恢复原始转写重放。 */
    @Test
    void resumeWithoutMessagesReplaysCachedTranscript() {
        AtomicInteger exec = new AtomicInteger();
        List<String> transcriptsAtExec = new ArrayList<>();
        String originalText = "违规回访原始转写：保本保收益，稳赚不赔，请恢复时仍检测此文本";
        AtomicReference<ApprovalStatus> decided = new AtomicReference<>();

        // adapter 会读取 input.lastUserText() 记录到列表；首次返回 interrupt 带 approvalId
        AguiAdapter capturing = new AguiAdapter() {
            public InvocationRequest toRequest(RunAgentInput in) {
                transcriptsAtExec.add(in.lastUserText());
                return InvocationRequest.builder().build();
            }
            public AgentInvocationPipeline.InvocationExecutor toExecutor(RunAgentInput in) {
                return ctx -> { exec.incrementAndGet(); return "v"; };
            }
            public AguiOutcome toOutcome(InvocationResult r) {
                // 仅首次挂起；重跑时 approvalId 由审批放行，不再抛异常，这里用一个开关区分
                return exec.get() == 1
                        ? new AguiOutcome("等待审批", "apr-cache", "请审批", Map.of())
                        : new AguiOutcome("质检完成", null, null, Map.of("verdict", "FAIL"));
            }
        };

        ApprovalRequest req = approval("apr-cache", ApprovalStatus.PENDING);
        req.setUserId("alice");
        req.setSessionId("cache-session");
        req.setTenantId("bank-a");
        AguiRunner runner = new AguiRunner(passthrough(), capturing, 8, 0,
                approvalService(req, decided));

        // 1) 首次：带原文 → interrupt，快照被缓存
        RunAgentInput first = input(originalText);
        runner.run(first, e -> {});
        assertEquals(1, transcriptsAtExec.size());

        // 2) resume：messages 为空 → 应从快照恢复原文
        AgentContextHolder.set(new AgentContext("bank-a", "approver", "web", "s1",
                List.of("COMPLIANCE"), "trace-cache"));
        RunAgentInput resume = new RunAgentInput();
        resume.setThreadId("resume-thread");
        resume.setRunId("run-resume");
        resume.setMessages(List.of());  // 关键：不带 messages
        resume.setResume(List.of(Map.of("approvalId", "apr-cache", "decision", "APPROVED")));
        runner.run(resume, e -> {});

        assertEquals(2, transcriptsAtExec.size(), "重跑应触发一次 toRequest");
        assertEquals(originalText, transcriptsAtExec.get(1),
                "resume 未带 messages 时应从快照恢复原始转写");
        assertEquals(2, exec.get());
    }

    /** resume + 仍 PENDING：产出 interrupt，等审批。 */
    @Test
    void resumeStillPendingProducesInterrupt() {
        AtomicInteger exec = new AtomicInteger();
        AtomicReference<ApprovalStatus> decided = new AtomicReference<>();
        ApprovalRequest req = approval("apr-3", ApprovalStatus.PENDING);
        AguiRunner runner = new AguiRunner(passthrough(), adapter("FAIL", exec),
                8, 0, approvalService(req, decided));

        AgentContextHolder.set(new AgentContext("bank-a", "approver", "web", "s1",
                List.of("COMPLIANCE"), "trace-3"));
        RunAgentInput in = input("违规回访转写");
        // 不带 decision：只查状态，不代做审批
        in.setResume(List.of(Map.of("approvalId", "apr-3")));

        List<AguiEvent> events = new ArrayList<>();
        runner.run(in, events::add);

        assertNull(decided.get(), "未带 decision 不应代做审批");
        assertEquals(0, exec.get());
        Map<String, Object> last = events.get(events.size() - 1).fields();
        @SuppressWarnings("unchecked")
        Map<String, Object> outcome = (Map<String, Object>) last.get("outcome");
        assertEquals("interrupt", outcome.get("type"));
    }
}
