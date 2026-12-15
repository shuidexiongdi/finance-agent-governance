package com.bank.agent.governance.eval;

import java.util.List;
import java.util.Map;

/**
 * 单条评测用例的业务规则证据。
 *
 * <p>报告里只有 verdict 无法让人工复核判定是否准确：必须同时看到
 * “输入了什么、违反了哪条规则、依据哪一行、哪些规则满足”。
 * 该结构把执行器内部的规则命中明细原样带到报告中，不依赖业务侧类型，
 * 因此 Starter 与具体质检规则解耦。</p>
 */
public record EvalRuleEvidence(
        /** 命中的违规规则编号，如 R09/R10/R23；_REVIEW 提示不计入。 */
        List<String> hitRules,
        /** 核对通过的规则编号。 */
        List<String> passedRules,
        /** 违规明细：code/severity/lineNo/quote/detail/deduction。 */
        List<Map<String, Object>> issues,
        /** 逐条规则核对：code/label/passed/evidence。 */
        List<Map<String, Object>> checkItems,
        /** 客户应答分类证据（如 CLEAR/NEGATIVE/VAGUE）。 */
        List<String> responseCategories,
        /** 命中规则合计扣分。 */
        int deduction,
        /** 本次实际送入质检的转写正文，便于在报告中直接复核输入。 */
        String transcript) {

    public EvalRuleEvidence {
        hitRules = hitRules == null ? List.of() : List.copyOf(hitRules);
        passedRules = passedRules == null ? List.of() : List.copyOf(passedRules);
        issues = issues == null ? List.of() : List.copyOf(issues);
        checkItems = checkItems == null ? List.of() : List.copyOf(checkItems);
        responseCategories = responseCategories == null ? List.of() : List.copyOf(responseCategories);
    }

    public static EvalRuleEvidence empty() {
        return new EvalRuleEvidence(List.of(), List.of(), List.of(), List.of(), List.of(), 0, null);
    }
}
