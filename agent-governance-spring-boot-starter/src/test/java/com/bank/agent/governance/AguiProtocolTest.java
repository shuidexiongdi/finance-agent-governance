package com.bank.agent.governance;

import com.bank.agent.governance.agui.AguiEvent;
import com.bank.agent.governance.agui.AguiOutcome;
import com.bank.agent.governance.agui.AguiRunner;
import com.bank.agent.governance.agui.RunAgentInput;
import com.bank.agent.governance.runtime.AgentInvocationPipeline;
import com.bank.agent.governance.runtime.InvocationResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** AG-UI 协议映射单测：事件序列、HITL 中断、RUN_ERROR、文本分块。 */
class AguiProtocolTest {

    /** 最小管线：不挂载任何 Hook，直接执行业务体返回结果。 */
    private AgentInvocationPipeline passthroughPipeline() {
        return new AgentInvocationPipeline(List.of(), null,
                new com.bank.agent.governance.config.GovernanceProperties());
    }

    private RunAgentInput input(String userText) {
        RunAgentInput in = new RunAgentInput();
        in.setThreadId("thread-1");
        in.setRunId("run-1");
        in.setMessages(List.of(new RunAgentInput.Message("m1", "user", userText)));
        return in;
    }

    private List<String> types(List<AguiEvent> events) {
        return events.stream().map(AguiEvent::type).toList();
    }

    @Test
    void successEventSequenceFollowsSpec() {
        AguiRunner runner = new AguiRunner(passthroughPipeline(), new com.bank.agent.governance.agui.AguiAdapter() {
            public com.bank.agent.governance.runtime.InvocationRequest toRequest(RunAgentInput in) {
                return com.bank.agent.governance.runtime.InvocationRequest.builder().build();
            }
            public AgentInvocationPipeline.InvocationExecutor toExecutor(RunAgentInput in) {
                return ctx -> "质检结论=PASS";
            }
            public AguiOutcome toOutcome(InvocationResult r) {
                return new AguiOutcome("质检结论=PASS", null, null, Map.of("verdict", "PASS"));
            }
        }, 6);

        List<AguiEvent> events = runner.run(input("合规回访"));
        List<String> t = types(events);
        assertEquals("RUN_STARTED", t.get(0));
        assertTrue(t.contains("STEP_STARTED"));
        assertTrue(t.contains("STEP_FINISHED"));
        assertEquals("TEXT_MESSAGE_START", t.get(t.indexOf("TEXT_MESSAGE_START")));
        assertTrue(t.contains("TEXT_MESSAGE_CONTENT"));
        assertTrue(t.contains("TEXT_MESSAGE_END"));
        assertTrue(t.contains("STATE_SNAPSHOT"));
        assertEquals("RUN_FINISHED", t.get(t.size() - 1));
        // 文本按 chunkSize=6 分块：内容事件应超过 1 条
        long contentCount = t.stream().filter("TEXT_MESSAGE_CONTENT"::equals).count();
        assertTrue(contentCount > 1, "长文本应分多块流式推送");

        // 校验字段规范
        Map<String, Object> first = events.get(0).fields();
        assertEquals("thread-1", first.get("threadId"));
        assertEquals("run-1", first.get("runId"));
        Map<String, Object> last = events.get(events.size() - 1).fields();
        @SuppressWarnings("unchecked")
        Map<String, Object> outcome = (Map<String, Object>) last.get("outcome");
        assertEquals("success", outcome.get("type"));
    }

    @Test
    void hitlInterruptUsesRunFinishedOutcome() {
        AguiRunner runner = new AguiRunner(passthroughPipeline(), new com.bank.agent.governance.agui.AguiAdapter() {
            public com.bank.agent.governance.runtime.InvocationRequest toRequest(RunAgentInput in) {
                return com.bank.agent.governance.runtime.InvocationRequest.builder().build();
            }
            public AgentInvocationPipeline.InvocationExecutor toExecutor(RunAgentInput in) {
                return ctx -> "质检结论=FAIL";
            }
            public AguiOutcome toOutcome(InvocationResult r) {
                return new AguiOutcome("质检结论=FAIL，等待复核", "apr-123", "请合规复核", Map.of());
            }
        });

        List<AguiEvent> events = runner.run(input("违规回访"));
        Map<String, Object> last = events.get(events.size() - 1).fields();
        assertEquals("RUN_FINISHED", last.get("type"));
        assertFalse(types(events).contains("INTERRUPT"), "AG-UI 1.0 不用独立 INTERRUPT 事件");
        @SuppressWarnings("unchecked")
        Map<String, Object> outcome = (Map<String, Object>) last.get("outcome");
        assertEquals("interrupt", outcome.get("type"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> interrupts = (List<Map<String, Object>>) outcome.get("interrupts");
        assertEquals(1, interrupts.size());
        assertEquals("apr-123", interrupts.get(0).get("id"));
        assertEquals("approval", interrupts.get(0).get("type"));
    }

    @Test
    void exceptionProducesRunError() {
        AguiRunner runner = new AguiRunner(passthroughPipeline(), new com.bank.agent.governance.agui.AguiAdapter() {
            public com.bank.agent.governance.runtime.InvocationRequest toRequest(RunAgentInput in) {
                throw new IllegalStateException("bad input");
            }
            public AgentInvocationPipeline.InvocationExecutor toExecutor(RunAgentInput in) {
                return ctx -> "never";
            }
            public AguiOutcome toOutcome(InvocationResult r) {
                return new AguiOutcome("", null, null, Map.of());
            }
        });

        List<AguiEvent> events = runner.run(input("任意"));
        Map<String, Object> last = events.get(events.size() - 1).fields();
        assertEquals("RUN_ERROR", last.get("type"));
        assertEquals("bad input", last.get("message"));
        assertEquals("IllegalStateException", last.get("code"));
    }

    @Test
    void sseFrameFormatIsValid() {
        AguiEvent event = AguiEvent.runStarted("t1", "r1");
        String sse = event.toSse("{\"type\":\"RUN_STARTED\"}");
        assertTrue(sse.startsWith("data: "));
        assertTrue(sse.endsWith("\n\n"));
    }
}
