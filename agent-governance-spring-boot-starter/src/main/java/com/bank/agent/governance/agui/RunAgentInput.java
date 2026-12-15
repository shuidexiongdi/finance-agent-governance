package com.bank.agent.governance.agui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AG-UI RunAgentInput：一次 run 的标准输入（对齐官方客户端请求）。
 *
 * <p>核心字段：threadId（会话）、runId（本次运行）、messages（对话消息）、
 * resume（HITL 恢复时携带的中断应答）。此外允许 tools/state/forwardedProps 扩展，
 * 治理层把它作为透传上下文（不参与鉴权，身份仍由 Header/JWT 决定）。</p>
 */
public class RunAgentInput {

    private String threadId;
    private String runId;
    private List<Message> messages = new ArrayList<>();
    private List<Map<String, Object>> resume = new ArrayList<>();
    private List<Map<String, Object>> tools = new ArrayList<>();
    private Map<String, Object> state = new LinkedHashMap<>();
    private Map<String, Object> forwardedProps = new LinkedHashMap<>();

    public static class Message {
        private String id;
        private String role;
        private String content;

        public Message() {}
        public Message(String id, String role, String content) {
            this.id = id; this.role = role; this.content = content;
        }
        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getRole() { return role; }
        public void setRole(String role) { this.role = role; }
        public String getContent() { return content; }
        public void setContent(String content) { this.content = content; }
    }

    /** 取最后一条 user 消息正文，作为业务查询输入。 */
    public String lastUserText() {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message m = messages.get(i);
            if (m != null && "user".equals(m.getRole()) && m.getContent() != null) {
                return m.getContent();
            }
        }
        return "";
    }

    public boolean isResume() {
        return resume != null && !resume.isEmpty();
    }

    public String getThreadId() { return threadId; }
    public void setThreadId(String threadId) { this.threadId = threadId; }
    public String getRunId() { return runId; }
    public void setRunId(String runId) { this.runId = runId; }
    public List<Message> getMessages() { return messages; }
    public void setMessages(List<Message> messages) { this.messages = messages == null ? List.of() : messages; }
    public List<Map<String, Object>> getResume() { return resume; }
    public void setResume(List<Map<String, Object>> resume) { this.resume = resume == null ? List.of() : resume; }
    public List<Map<String, Object>> getTools() { return tools; }
    public void setTools(List<Map<String, Object>> tools) { this.tools = tools == null ? List.of() : tools; }
    public Map<String, Object> getState() { return state; }
    public void setState(Map<String, Object> state) { this.state = state == null ? Map.of() : state; }
    public Map<String, Object> getForwardedProps() { return forwardedProps; }
    public void setForwardedProps(Map<String, Object> forwardedProps) {
        this.forwardedProps = forwardedProps == null ? Map.of() : forwardedProps;
    }
}
