package com.bank.agent.governance.memory;

import java.util.List;

/**
 * 三层记忆存储契约。
 * STM 按 tenant+session 保存对话窗口；LTM 跨会话持久化有价值片段并做关键词召回；
 * UserProfile 保存结构化画像。所有方法都带 tenantId，实现方必须保证租户隔离。
 */
public interface MemoryStore {

    /** 追加一条 STM 消息。 */
    void appendShortTerm(MemoryMessage message);

    /** 读取 STM 窗口，按时间正序，最多 limit 条。 */
    List<MemoryMessage> readShortTerm(String tenantId, String sessionId, int limit);

    /** 写入一条 LTM 片段（含重要性评分）。 */
    void saveLongTerm(MemoryMessage message);

    /** 按关键词召回 LTM，按命中度与重要性排序，最多 limit 条。 */
    List<MemoryMessage> recallLongTerm(String tenantId, String userId, String query, int limit);

    /** 保存画像。 */
    void saveProfile(UserProfile profile);

    /** 读取画像，无则返回空画像对象。 */
    UserProfile loadProfile(String tenantId, String userId);
}
