package com.bank.agent.governance.memory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 记忆注入的分层 token 预算：P2 画像 / P3 近期对话 / P4 相关历史各有独立额度，
 * 并记录每层实际用量与是否发生裁剪，供治理数据端点观测"预算是否真实生效"。
 *
 * <p>优先级 P2 &gt; P3 &gt; P4：额度相互独立，预算耗尽时只牺牲本层，不会挤占更高优先级层。
 * 这与旧的单一字符池（各层动态抢额度）不同——分层额度是"硬隔离"的。</p>
 */
public class MemoryBudget {

    private final int totalTokens;
    private final int usableTokens;
    private final int profileTokens;
    private final int shortTermTokens;
    private final int longTermTokens;

    private int usedProfileTokens;
    private int usedShortTermTokens;
    private int usedLongTermTokens;
    private boolean clippedProfile;
    private boolean clippedShortTerm;
    private boolean clippedLongTerm;

    public MemoryBudget(int totalTokens, int usableTokens,
                        int profileTokens, int shortTermTokens, int longTermTokens) {
        this.totalTokens = totalTokens;
        this.usableTokens = usableTokens;
        this.profileTokens = profileTokens;
        this.shortTermTokens = shortTermTokens;
        this.longTermTokens = longTermTokens;
    }

    /** 按 P2 额度裁剪并记录用量。 */
    public String clipProfile(String text, Tokenizer tokenizer) {
        String clipped = tokenizer.clip(text, profileTokens);
        usedProfileTokens = tokenizer.count(clipped);
        clippedProfile = !clipped.equals(text);
        return clipped;
    }

    /** 按 P3 额度裁剪并记录用量。 */
    public String clipShortTerm(String summary, Tokenizer tokenizer) {
        String clipped = tokenizer.clip(summary, shortTermTokens);
        usedShortTermTokens = tokenizer.count(clipped);
        clippedShortTerm = !clipped.equals(summary);
        return clipped;
    }

    /** P4 相关历史剩余可用额度（逐条装配时调用）。 */
    public int remainingLongTermTokens(Tokenizer tokenizer) {
        return Math.max(0, longTermTokens - usedLongTermTokens);
    }

    /** 记录一条 P4 历史的实际 token 用量并累加。 */
    public void recordLongTerm(String piece, Tokenizer tokenizer, boolean wasClipped) {
        usedLongTermTokens += tokenizer.count(piece);
        clippedLongTerm |= wasClipped;
    }

    public int getTotalTokens() { return totalTokens; }
    public int getUsableTokens() { return usableTokens; }
    public int getProfileTokens() { return profileTokens; }
    public int getShortTermTokens() { return shortTermTokens; }
    public int getLongTermTokens() { return longTermTokens; }
    public int getUsedProfileTokens() { return usedProfileTokens; }
    public int getUsedShortTermTokens() { return usedShortTermTokens; }
    public int getUsedLongTermTokens() { return usedLongTermTokens; }
    public boolean isClippedProfile() { return clippedProfile; }
    public boolean isClippedShortTerm() { return clippedShortTerm; }
    public boolean isClippedLongTerm() { return clippedLongTerm; }
    public int getUsedTotalTokens() {
        return usedProfileTokens + usedShortTermTokens + usedLongTermTokens;
    }

    /** 可观测快照：配置额度、实际用量、是否裁剪一次说清。 */
    public Map<String, Object> toStatsMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("totalTokens", totalTokens);
        m.put("usableTokens", usableTokens);
        m.put("profileTokens", profileTokens);
        m.put("shortTermTokens", shortTermTokens);
        m.put("longTermTokens", longTermTokens);
        m.put("usedProfileTokens", usedProfileTokens);
        m.put("usedShortTermTokens", usedShortTermTokens);
        m.put("usedLongTermTokens", usedLongTermTokens);
        m.put("usedTotalTokens", getUsedTotalTokens());
        m.put("clippedProfile", clippedProfile);
        m.put("clippedShortTerm", clippedShortTerm);
        m.put("clippedLongTerm", clippedLongTerm);
        return m;
    }
}
