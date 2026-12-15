package com.bank.qc;

import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.model.QcResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 质检规则引擎单测：覆盖合规通过、禁用话术、必检项缺失三类判定。 */
class QcRuleEngineTest {

    private final QcRuleEngine engine = new QcRuleEngine();

    private static final String COMPLIANT =
            "坐席：您好，请问是张伟先生本人吗？\n" +
            "客户：是的，我是张伟。\n" +
            "坐席：好的，您购买的是稳盈理财计划，合同号 BK202601001。\n" +
            "客户：是的。\n" +
            "坐席：该产品风险等级为R3，收益不确定，可能发生亏损，请您了解。\n" +
            "客户：我了解了。\n" +
            "坐席：费用方面，年管理费1.5%，会从账户中扣费。\n" +
            "客户：好的。\n" +
            "坐席：犹豫期15天，退保会有现金价值损失，请您注意。\n" +
            "客户：明白。\n" +
            "坐席：请问您是否清楚以上内容？\n" +
            "客户：清楚，谢谢。";

    @Test
    void compliantTranscriptPasses() {
        QcResult r = engine.inspect(COMPLIANT);
        assertEquals("PASS", r.getVerdict());
        assertEquals("LOW", r.getRiskLevel());
        assertTrue(r.getIssues().isEmpty());
        assertEquals(12, r.getTotalLines());
        assertTrue(r.getMandatoryItems().stream().allMatch(QcResult.CheckItem::isPassed));
    }

    @Test
    void forbiddenPhrasesFail() {
        String t = "坐席：您好，请问是张伟先生本人吗？\n客户：是的。\n" +
                "坐席：这个产品保本保息、稳赚不赔，绝对零风险。\n客户：好的。\n" +
                "坐席：内部消息，肯定不会亏。\n客户：那我买了。";
        QcResult r = engine.inspect(t);
        assertEquals("FAIL", r.getVerdict());
        assertEquals("HIGH", r.getRiskLevel());
        assertTrue(r.getIssues().stream()
                .anyMatch(i -> "FORBIDDEN_PHRASE".equals(i.getCode())
                        && i.getDetail().contains("保本保息")));
    }

    @Test
    void missingMandatoryItemsDetected() {
        QcResult r = engine.inspect("坐席：您好。\n客户：好的。");
        assertEquals("FAIL", r.getVerdict());
        assertTrue(r.getIssues().stream()
                .anyMatch(i -> i.getCode().startsWith("MISSING_")));
    }

    @Test
    void emptyTranscriptGoesToManualReview() {
        QcResult r = engine.inspect("  ");
        assertEquals("MANUAL_REVIEW", r.getVerdict());
        assertEquals(0, r.getTotalLines());
    }

    @Test
    void transcriptHashIsStable() {
        assertEquals(engine.inspect(COMPLIANT).getTranscriptHash(),
                engine.inspect(COMPLIANT).getTranscriptHash());
        assertNotEquals(engine.inspect(COMPLIANT).getTranscriptHash(),
                engine.inspect("其他内容").getTranscriptHash());
    }
}
