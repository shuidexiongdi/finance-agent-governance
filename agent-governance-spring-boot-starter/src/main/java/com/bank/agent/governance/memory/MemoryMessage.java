package com.bank.agent.governance.memory;

import java.time.Instant;

/**
 * 一条短期/长期记忆消息。STM 保存对话轮次，LTM 保存有价值的历史片段。
 * 内容只存业务原文；PII 由存储层按需脱敏，审计侧一律只引用摘要。
 */
public class MemoryMessage {
    private String id;
    private String tenantId;
    private String userId;
    private String sessionId;
    private String role;      // user / assistant
    private String content;
    private double importance; // LTM 价值评分，STM 恒为 0
    private long tokens;
    private Instant createdAt;

    public MemoryMessage() {}

    public MemoryMessage(String tenantId, String userId, String sessionId,
                         String role, String content, Instant createdAt) {
        this.tenantId = tenantId;
        this.userId = userId;
        this.sessionId = sessionId;
        this.role = role;
        this.content = content;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public double getImportance() { return importance; }
    public void setImportance(double importance) { this.importance = importance; }
    public long getTokens() { return tokens; }
    public void setTokens(long tokens) { this.tokens = tokens; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    /**
     * 无 tokenizer 依赖的保守 token 估算：CJK 字符约 1.5 token/字，其余约 4 字符/token。
     * 写入记忆时落库，供预算统计与可观测使用；真实模型接入后可替换为精确 tokenizer。
     */
    public static long estimateTokens(String s) {
        if (s == null || s.isEmpty()) return 0;
        int cjk = 0, other = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) cjk++; else other++;
        }
        // CJK 约 1.5 token/字，非 CJK 约 0.25 token/字符
        return Math.round(cjk * 1.5 + other * 0.25);
    }
}
