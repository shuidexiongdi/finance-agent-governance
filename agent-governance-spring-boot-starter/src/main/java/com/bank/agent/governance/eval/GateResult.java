package com.bank.agent.governance.eval;

import java.time.Instant;
import java.util.List;

/** 门禁判定结果：通过/阻断 + 逐项阈值检查 + 基线/候选对比摘要。 */
public record GateResult(
        boolean passed,
        String baselineReportId,
        String candidateReportId,
        String baselineVersion,
        String candidateVersion,
        List<String> violations,
        List<String> comparisons,
        Instant createdAt) {

    public GateResult {
        violations = List.copyOf(violations);
        comparisons = List.copyOf(comparisons);
    }
}
