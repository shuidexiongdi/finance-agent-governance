package com.bank.agent.governance.eval;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** 判定结果：通过/失败/需人工，附四维度依据与逐项打分。 */
public record Judgement(
        Outcome outcome,
        double score,
        String reason,
        Map<String, Object> details) {

    public enum Outcome { PASS, FAIL, HUMAN_REVIEW }

    public Judgement {
        // LinkedHashMap 允许 null 值（期望字段可为空），Map.copyOf 不允许
        details = details == null ? Map.of() : new TreeMap<>(details);
    }

    public static Judgement pass(double score, String reason, Map<String, Object> details) {
        return new Judgement(Outcome.PASS, score, reason, details);
    }

    public static Judgement fail(double score, String reason, Map<String, Object> details) {
        return new Judgement(Outcome.FAIL, score, reason, details);
    }

    public static Judgement human(String reason, Map<String, Object> details) {
        return new Judgement(Outcome.HUMAN_REVIEW, 0.0, reason, details);
    }

    public boolean passed() { return outcome == Outcome.PASS; }
}
