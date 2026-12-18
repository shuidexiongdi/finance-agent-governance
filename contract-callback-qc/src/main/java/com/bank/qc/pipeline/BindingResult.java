package com.bank.qc.pipeline;

import java.util.List;

/** L2 案例绑定结论：fail-closed，任一关键字段不一致即拒绝判定。 */
public record BindingResult(
        boolean accepted,
        String decision,
        String caseId,
        String bundleFingerprint,
        List<String> mismatches,
        List<String> matched,
        List<String> unobservable,
        List<String> whitelisted,
        List<String> manualConflicts,
        String reason) {

    public static final String ACCEPT = "ACCEPT";
    public static final String CASE_MISMATCH = "CASE_MISMATCH";
    public static final String INSUFFICIENT_EVIDENCE = "INSUFFICIENT_EVIDENCE";
    /** 调用方断言为同案例数据（未做机器绑定校验）：可判定，但结果不得作为合规结论。 */
    public static final String CALLER_ASSERTED = "CALLER_ASSERTED";

    /** 机器校验结果是否可信（ACCEPT 才是可作合规结论的绑定）。 */
    public boolean verified() {
        return accepted && ACCEPT.equals(decision);
    }

    /** 保留原校验明细，但按调用方断言放行；mismatches 仍随结果返回供复核。 */
    public BindingResult asCallerAsserted(String note) {
        return new BindingResult(true, CALLER_ASSERTED, caseId, bundleFingerprint,
                mismatches, matched, unobservable, whitelisted, manualConflicts, note);
    }
}
