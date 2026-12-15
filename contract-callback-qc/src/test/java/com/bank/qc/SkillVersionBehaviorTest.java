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
 * 验证 SkillsHub 版本确实改变判定行为：同一段转写文本，
 * 基线版本判 PASS，候选版本（新增禁用话术）判 FAIL。
 * 这是"远程发布/灰度/回滚真实生效"的核心证据。
 */
class SkillVersionBehaviorTest {

    private final QcRuleEngine engine = new QcRuleEngine();

    /** 一段满足全部必检项、无默认禁用话术的合规转写。 */
    private static final String TEXT =
            "坐席：您好，请问是张伟先生本人吗？\n" +
            "客户：是的，我是张伟。\n" +
            "坐席：您购买的是稳盈理财计划，合同号 BK202601001。\n" +
            "客户：是的。\n" +
            "坐席：该产品风险等级为R3，收益不确定，可能发生亏损，请您了解。\n" +
            "客户：我了解了。\n" +
            "坐席：费用方面，年管理费1.5%，会从账户中扣费。\n" +
            "客户：好的。\n" +
            "坐席：犹豫期15天，退保会有现金价值损失，请您注意。\n" +
            "客户：明白。\n" +
            "坐席：请问您是否清楚以上内容？\n" +
            "客户：清楚，谢谢。\n" +
            "坐席：另外说明，本产品承诺足额兑付。\n" +
            "客户：好的。";

    @Test
    void baselinePassesCandidateFails() {
        SkillRuleSpec baseline = QcRuleEngine.defaultSpec();
        QcResult v1 = engine.inspect(TEXT, baseline);
        assertEquals("PASS", v1.getVerdict(), "基线规则下该文本应通过");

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
    void removingMandatoryRuleChangesCheckItems() {
        SkillRuleSpec baseline = QcRuleEngine.defaultSpec();
        QcResult v1 = engine.inspect("坐席：您好。\n客户：好的。", baseline);
        assertTrue(v1.getIssues().stream().anyMatch(i -> i.getCode().startsWith("MISSING_")));

        Map<String, List<String>> mandatory = new LinkedHashMap<>(baseline.mandatory());
        mandatory.clear();
        SkillRuleSpec relaxed = new SkillRuleSpec(
                mandatory, baseline.forbidden(), baseline.promptTemplate(), "放宽必检项");
        QcResult v2 = engine.inspect("坐席：您好。\n客户：好的。", relaxed);
        assertTrue(v2.getMandatoryItems().isEmpty(), "移除必检项后不应再有检查项");
    }
}
