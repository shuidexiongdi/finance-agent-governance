package com.bank.qc;

import com.bank.qc.engine.QcRuleCatalog;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.engine.ResponseClassifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bank.qc.model.QcResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 真实规则质检引擎单测：规则来自 Excel「新契约回访」25 条扣分规则。 */
class QcRuleEngineTest {

    private final QcRuleCatalog catalog = new QcRuleCatalog(new ObjectMapper());
    private final ResponseClassifier classifier = new ResponseClassifier(new ObjectMapper());
    private final QcRuleEngine engine = new QcRuleEngine(catalog, classifier);

    /** 不触发任何真实规则锚点的合规转写。 */
    private static final String COMPLIANT =
            "坐席：您好，请问这是张伟先生吗？\n" +
            "客户：是，我是张伟。\n" +
            "坐席：好的，感谢您的配合，祝您生活愉快。\n" +
            "客户：谢谢。";

    /** 命中 R09 含糊确认、R10 程度词、R23 错误告知的违规转写。 */
    private static final String VIOLATION =
            "坐席：您好，请问是张伟先生本人吗？\n" +
            "客户：是的。\n" +
            "坐席：这个产品的收益基本能保证，大概每年五个点，这点您都了解了吗？\n" +
            "客户：嗯。\n" +
            "坐席：我查询到您在保满林后，退还给您的现金价值大于您所交的保费。\n" +
            "客户：好的。";

    @Test
    void loadsAllTwentyFiveRealRules() {
        assertEquals(25, catalog.size(), "应加载 Excel 中 25 条真实扣分规则");
        assertTrue(catalog.findById("R10").isPresent());
        assertEquals("3.处理事宜/问题解决", catalog.findById("R10").orElseThrow().directory());
    }

    @Test
    void compliantTranscriptPasses() {
        QcResult r = engine.inspect(COMPLIANT);
        assertEquals("PASS", r.getVerdict(), r.getSummary());
        assertEquals("LOW", r.getRiskLevel());
        assertEquals(0, r.getDeduction());
        assertEquals(25, r.getMandatoryItems().size());
    }

    @Test
    void realRulesDetectViolationsWithEvidence() {
        QcResult r = engine.inspect(VIOLATION);
        assertEquals("FAIL", r.getVerdict(), r.getSummary());
        assertEquals("HIGH", r.getRiskLevel());
        assertTrue(r.getDeduction() >= 60, "至少命中 R09/R10/R23 三条，扣 60 分");
        assertNotNull(r.getIssues().stream().filter(i -> "R09".equals(i.getCode())).findFirst().orElse(null),
                "应命中 R09 含糊确认");
        assertNotNull(r.getIssues().stream().filter(i -> "R10".equals(i.getCode())).findFirst().orElse(null),
                "应命中 R10 程度词");
        assertNotNull(r.getIssues().stream().filter(i -> "R23".equals(i.getCode())).findFirst().orElse(null),
                "应命中 R23 错误告知");
        assertTrue(r.getIssues().stream().filter(i -> "R10".equals(i.getCode()))
                .anyMatch(i -> i.getDetail().contains("扣30分") || i.getDetail().contains("扣 30")),
                "问题应带真实扣分与规则编号");
    }

    @Test
    void negativeResponseRecordedAsClearTriggersRule() {
        String text = "坐席：请问您是否了解保险责任？\n" +
                "客户：不了解。\n" +
                "坐席：那好的，我给您记录为了解，我们继续下一题。";
        QcResult r = engine.inspect(text);
        assertEquals("FAIL", r.getVerdict(), r.getSummary());
        assertTrue(r.getIssues().stream().anyMatch(i -> "R12".equals(i.getCode())),
                "客户否定应答却记录为了解，应命中 R12");
        assertTrue(r.getResponseCategories().stream().anyMatch(s -> s.contains("NEGATIVE")),
                "应答分类证据应含 NEGATIVE");
    }

    @Test
    void conditionWithoutRemedyTriggersRule() {
        String text = "坐席：请问您收到电子保单了吗？\n" +
                "客户：我没收到电子保单。\n" +
                "坐席：好的，那我们继续下一个问题。";
        QcResult r = engine.inspect(text);
        assertEquals("FAIL", r.getVerdict(), r.getSummary());
        assertTrue(r.getIssues().stream().anyMatch(i -> "R08".equals(i.getCode())),
                "客户称未收保单但坐席未再次确认，应命中 R08");
    }

    @Test
    void classifierHandlesCombinedResponse() {
        ResponseClassifier.Classification c = classifier.classify("不了解，行了行了别问了");
        assertTrue(c.contains("NEGATIVE"));
        assertTrue(c.contains("UNCOOPERATIVE"));
        assertTrue(c.combined);
        assertEquals("NEGATIVE", c.primary, "组合含否定应按否定处理（R17）");
    }

    @Test
    void emptyTranscriptGoesToManualReview() {
        QcResult r = engine.inspect("  ");
        assertEquals("MANUAL_REVIEW", r.getVerdict());
        assertEquals(0, r.getTotalLines());
    }

    @Test
    void transcriptHashIsStable() {
        assertEquals(engine.inspect(COMPLIANT).getTranscriptHash(), engine.inspect(COMPLIANT).getTranscriptHash());
        assertNotEquals(engine.inspect(COMPLIANT).getTranscriptHash(), engine.inspect("其他内容").getTranscriptHash());
    }
}
