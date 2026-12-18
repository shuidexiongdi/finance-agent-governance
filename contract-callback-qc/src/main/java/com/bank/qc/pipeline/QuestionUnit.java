package com.bank.qc.pipeline;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L3 最小判定单元：题目级，替代「文本行」。
 *
 * <p>{题号, 渲染后标准话术, 坐席实际话术, 客户应答序列, 解释/再确认动作, 勾选结果, 证据行号[], 对齐置信度}。
 * 未对齐的坐席句登记为「非标准题/追问/差异题」，不强行归入。</p>
 */
public class QuestionUnit {

    public record Response(int lineNo, String text, String category) {}
    public record Action(int lineNo, String text, String type) {}

    private final int no;
    private final String name;
    private final String standardScript;
    private final String verbatim;
    private final String agentScript;
    private final int agentLineNo;
    private final double alignmentScore;
    private final List<Response> responses = new ArrayList<>();
    private final List<Action> actions = new ArrayList<>();
    private final List<Integer> evidenceLines = new ArrayList<>();
    private String checked;
    private boolean differenceQuestion;

    public QuestionUnit(int no, String name, String standardScript, String verbatim) {
        this(no, name, standardScript, verbatim, "", -1, 0.0);
    }

    public QuestionUnit(int no, String name, String standardScript, String verbatim,
                        String agentScript, int agentLineNo, double alignmentScore) {
        this.no = no;
        this.name = name;
        this.standardScript = standardScript;
        this.verbatim = verbatim;
        this.agentScript = agentScript;
        this.agentLineNo = agentLineNo;
        this.alignmentScore = alignmentScore;
        if (agentLineNo > 0) evidenceLines.add(agentLineNo);
    }

    public int getNo() { return no; }
    public String getName() { return name; }
    public String getStandardScript() { return standardScript; }
    public String getVerbatim() { return verbatim; }
    public String getAgentScript() { return agentScript; }
    public int getAgentLineNo() { return agentLineNo; }
    public double getAlignmentScore() { return alignmentScore; }
    public List<Response> getResponses() { return responses; }
    public List<Action> getActions() { return actions; }
    public List<Integer> getEvidenceLines() { return evidenceLines; }
    public String getChecked() { return checked; }
    public void setChecked(String checked) { this.checked = checked; }
    public boolean isDifferenceQuestion() { return differenceQuestion; }
    public void setDifferenceQuestion(boolean differenceQuestion) { this.differenceQuestion = differenceQuestion; }

    public boolean aligned() { return agentLineNo > 0 && alignmentScore >= 0.35; }

    public void addResponse(Response r) { responses.add(r); evidenceLines.add(r.lineNo()); }
    public void addAction(Action a) { actions.add(a); evidenceLines.add(a.lineNo()); }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("no", no);
        m.put("name", name);
        m.put("standardScript", standardScript);
        m.put("agentScript", agentScript);
        m.put("agentLineNo", agentLineNo);
        m.put("alignmentScore", alignmentScore);
        m.put("aligned", aligned());
        m.put("differenceQuestion", differenceQuestion);
        m.put("checked", checked);
        m.put("responses", responses.stream().map(r -> Map.<String, Object>of(
                "lineNo", r.lineNo(), "text", r.text(), "category", r.category())).toList());
        m.put("actions", actions.stream().map(a -> Map.<String, Object>of(
                "lineNo", a.lineNo(), "text", a.text(), "type", a.type())).toList());
        m.put("evidenceLines", evidenceLines);
        return m;
    }
}
