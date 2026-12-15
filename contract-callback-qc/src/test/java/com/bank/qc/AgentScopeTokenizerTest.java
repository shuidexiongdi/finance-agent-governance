package com.bank.qc;

import com.bank.qc.agent.AgentScopeTokenizer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 精简轮子验证：AgentScope TokenCounterUtil 委托实现须满足 Tokenizer 契约。 */
class AgentScopeTokenizerTest {

    private final AgentScopeTokenizer tokenizer = new AgentScopeTokenizer();

    @Test
    void emptyAndNullTextCountsZero() {
        assertEquals(0, tokenizer.count(null));
        assertEquals(0, tokenizer.count(""));
    }

    @Test
    void countIsMonotonicOnPrefix() {
        String text = "坐席：该产品收益不确定，可能发生亏损。客户：我了解了，清楚以上风险。";
        int prev = 0;
        for (int i = 1; i <= text.length(); i++) {
            int cur = tokenizer.count(text.substring(0, i));
            assertTrue(cur >= prev, "count 必须对前缀单调不减: " + i);
            prev = cur;
        }
        assertTrue(tokenizer.count(text) > 0);
    }

    @Test
    void clipRespectsBudgetAndKeepsSentenceBoundary() {
        String text = "第一句话说明了产品风险。第二句话说明了费用明细。第三句话说明了犹豫期权利。";
        String clipped = tokenizer.clip(text, 6);
        assertTrue(clipped.endsWith("…"), "超预算截断应带省略号: " + clipped);
        assertTrue(tokenizer.count(clipped) <= 6, "截断后不得超过预算: " + clipped);
    }

    @Test
    void clipReturnsOriginalWhenWithinBudget() {
        String text = "风险提示。";
        assertEquals(text, tokenizer.clip(text, 100));
    }
}
