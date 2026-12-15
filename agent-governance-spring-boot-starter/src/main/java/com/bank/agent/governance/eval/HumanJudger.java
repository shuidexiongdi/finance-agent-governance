package com.bank.agent.governance.eval;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 人工判定器：未被人工标注的用例默认转 HUMAN_REVIEW，标注后按人工结论计入。 */
public class HumanJudger implements Judger {

    private final Map<String, Boolean> labels = new ConcurrentHashMap<>();
    private final Map<String, String> notes = new ConcurrentHashMap<>();

    @Override
    public String name() {
        return "human";
    }

    @Override
    public Judgement judge(EvalCase c, EvalObservation o) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("traceId", o.traceId());
        details.put("reasoning", o.reasoning());
        details.put("decisionPath", o.decisionPath());
        Boolean label = labels.get(c.id());
        if (label == null) {
            return Judgement.human("该用例尚未人工标注，需复核后计入准确率", details);
        }
        details.put("note", notes.get(c.id()));
        details.put("labeler", "manual");
        return new Judgement(label ? Judgement.Outcome.PASS : Judgement.Outcome.FAIL,
                label ? 1.0 : 0.0, label ? "人工判定通过" : "人工判定不通过", details);
    }

    public void label(String caseId, boolean pass, String note) {
        labels.put(caseId, pass);
        if (note != null) notes.put(caseId, note);
    }

    public boolean hasLabel(String caseId) {
        return labels.containsKey(caseId);
    }
}
