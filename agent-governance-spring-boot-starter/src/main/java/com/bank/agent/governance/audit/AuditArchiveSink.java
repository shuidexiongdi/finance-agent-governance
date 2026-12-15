package com.bank.agent.governance.audit;

/**
 * 审计冷归档扩展点（SDK 无关）。
 *
 * <p>在线审计查询走 {@link AuditLogRepository}（结构化表 + 索引），冷归档走本接口：
 * 业务方可接对象存储/AgentScope TranscriptStore/日志平台，按租户与会话分片留存，
 * 满足监管留存期要求。Starter 只定义 SPI，不绑定任何具体存储实现，保持零 SDK 依赖。</p>
 *
 * <p>实现必须自行保证：租户隔离、幂等、异常不外抛（由调用方兜底隔离）。</p>
 */
public interface AuditArchiveSink {

    /** 归档一条已脱敏的审计事件；seq 为该租户会话内的单调递增序号。 */
    void archive(AuditEvent event, long seq);
}
