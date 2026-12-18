package com.bank.qc.pipeline;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 判定证据：规则ID / 判定方式 / 判定层 / 命中依据 / 证据行号 / 系统值 / 实际值。 */
public record VerdictEvidence(
        String ruleId,
        String judgeMode,
        String layer,
        String basis,
        List<Integer> lineNos,
        String systemValue,
        String actualValue,
        boolean violation,
        boolean actionable,
        String reason) {

    public static final String MODE_DETERMINISTIC = "DETERMINISTIC";
    public static final String MODE_SYSTEM_DATA = "SYSTEM_DATA";
    public static final String MODE_LLM_SEMANTIC = "LLM_SEMANTIC";
    public static final String MODE_MANUAL = "MANUAL";

    public static final String LAYER_L4A = "L4a";
    public static final String LAYER_L4B = "L4b";
    public static final String LAYER_L4C = "L4c";
    public static final String LAYER_MANUAL = "MANUAL";

    /** 无证据行号、无权威值的结论不得计入自动 verdict。 */
    public boolean verifiable() {
        return actionable && (lineNos != null && !lineNos.isEmpty() || systemValue != null);
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ruleId", ruleId);
        m.put("judgeMode", judgeMode);
        m.put("layer", layer);
        m.put("basis", basis);
        m.put("lineNos", lineNos);
        m.put("systemValue", systemValue);
        m.put("actualValue", actualValue);
        m.put("violation", violation);
        m.put("actionable", actionable);
        m.put("verifiable", verifiable());
        m.put("reason", reason);
        return m;
    }
}
