package com.bank.agent.governance.eval;

import java.util.List;

/**
 * 评测用例：一条可重复执行的输入 + 期望结论。
 * expected* 字段为空表示不校验该维度。
 */
public record EvalCase(
        String id,
        String name,
        String scenario,
        String query,
        String transcript,
        String expectedVerdict,
        String expectedRisk,
        String expectedSkill,
        Boolean expectedComplianceReject,
        Boolean expectedBlocked,
        List<String> tags,
        String judger,
        boolean enabled) {

    public EvalCase {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public static EvalCase of(String id, String name, String query, String transcript,
                              String expectedVerdict, String expectedRisk, String expectedSkill,
                              boolean expectedComplianceReject, String... tags) {
        return new EvalCase(id, name, "default", query, transcript, expectedVerdict,
                expectedRisk, expectedSkill, expectedComplianceReject, null,
                List.of(tags), "rule", true);
    }
}
