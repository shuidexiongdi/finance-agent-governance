package com.bank.qc;

import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.model.QcResult;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 SkillsHub 版本确实改变判定行为：同一段真实回访转写文本，
 * 基线版本判 PASS，候选版本（新增禁用话术）判 FAIL。
 */
class SkillVersionBehaviorTest {

    private final QcRuleEngine engine = new QcRuleEngine();

    /** 一段不触发真实规则、无默认禁用话术的合规转写。 */
    private static final String TEXT =
            "坐席：您好，请问这是张伟先生吗？\n" +
            "客户：是，我是张伟。\n" +
            "坐席：另外说明，本产品承诺足额兑付。\n" +
            "客户：好的。";

    @Test
    void baselinePassesCandidateFails() {
        SkillRuleSpec baseline = QcRuleEngine.defaultSpec();
        QcResult v1 = engine.inspect(TEXT, baseline);
        assertEquals("PASS", v1.getVerdict(), v1.getSummary());

        Map<String, String> forbidden = new LinkedHashMap<>(baseline.forbidden());
        forbidden.put("足额兑付", "候选版本新增：禁止承诺兑付");
        SkillRuleSpec candidate = new SkillRuleSpec(
                baseline.mandatory(), forbidden, baseline.promptTemplate(), "候选版本");

        QcResult v2 = engine.inspect(TEXT, candidate);
        assertEquals("FAIL", v2.getVerdict(), "候选规则下应命中新增禁用话术而失败");
        assertEquals("HIGH", v2.getRiskLevel());
        assertTrue(v2.getIssues().stream().anyMatch(i ->
                "FORBIDDEN_PHRASE".equals(i.getCode()) && i.getDetail().contains("足额兑付")));

        assertNotEquals(v1.getModel(), v2.getModel(), "不同规则版本应体现在模型指纹上");
    }

    @Test
    void removingRulesChangesCheckItems() {
        SkillRuleSpec baseline = QcRuleEngine.defaultSpec();
        QcResult v1 = engine.inspect("坐席：您好。\n客户：好的。", baseline);
        assertEquals(25, v1.getMandatoryItems().size(), "基线应有 25 条真实规则检查项");

        Map<String, List<String>> mandatory = new LinkedHashMap<>();
        SkillRuleSpec relaxed = new SkillRuleSpec(
                mandatory, Map.of(), baseline.promptTemplate(), "移除全部规则");
        QcResult v2 = engine.inspect("坐席：您好。\n客户：好的。", relaxed);
        assertTrue(v2.getMandatoryItems().isEmpty(), "移除规则后不应再有检查项");
        assertEquals("PASS", v2.getVerdict());
    }
}
