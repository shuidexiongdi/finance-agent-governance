package com.bank.qc.pipeline;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L5 常驻诊断产物：把「识别过程 6 步」固化为一等产物。
 *
 * <p>解析轮次 / 分类结果 / 锚点命中位置 / 清洗前后对比 / 案例绑定结果 /
 * 题目对齐结果 / 差异归因 / 回归用例建议。</p>
 */
public class Diagnostics {

    public record Diff(String layer, String ruleId, String engineValue, String baselineValue,
                       String attribution, String suggestedCaseId) {}

    private final Map<String, Object> parsing = new LinkedHashMap<>();
    private final List<Map<String, Object>> classifications = new ArrayList<>();
    private final List<Map<String, Object>> anchorHits = new ArrayList<>();
    private final Map<String, Object> cleaningComparison = new LinkedHashMap<>();
    private final Map<String, Object> binding = new LinkedHashMap<>();
    private final List<Map<String, Object>> questionAlignment = new ArrayList<>();
    private final List<Map<String, Object>> evidence = new ArrayList<>();
    private final List<Diff> diffs = new ArrayList<>();
    private final List<String> suggestedCases = new ArrayList<>();
    private final List<String> gapNotes = new ArrayList<>();

    public Map<String, Object> getParsing() { return parsing; }
    public List<Map<String, Object>> getClassifications() { return classifications; }
    public List<Map<String, Object>> getAnchorHits() { return anchorHits; }
    public Map<String, Object> getCleaningComparison() { return cleaningComparison; }
    public Map<String, Object> getBinding() { return binding; }
    public List<Map<String, Object>> getQuestionAlignment() { return questionAlignment; }
    public List<Map<String, Object>> getEvidence() { return evidence; }
    public List<Diff> getDiffs() { return diffs; }
    public List<String> getSuggestedCases() { return suggestedCases; }
    public List<String> getGapNotes() { return gapNotes; }

    public void addDiff(Diff d) {
        diffs.add(d);
        if (d.suggestedCaseId() != null && !suggestedCases.contains(d.suggestedCaseId())) {
            suggestedCases.add(d.suggestedCaseId());
        }
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("parsing", parsing);
        m.put("classifications", classifications);
        m.put("anchorHits", anchorHits);
        m.put("cleaningComparison", cleaningComparison);
        m.put("binding", binding);
        m.put("questionAlignment", questionAlignment);
        m.put("evidence", evidence);
        m.put("diffs", diffs.stream().map(d -> Map.<String, Object>of(
                "layer", d.layer(), "ruleId", d.ruleId(), "engineValue", d.engineValue(),
                "baselineValue", d.baselineValue(), "attribution", d.attribution(),
                "suggestedCaseId", d.suggestedCaseId() == null ? "" : d.suggestedCaseId())).toList());
        m.put("suggestedCases", suggestedCases);
        m.put("gapNotes", gapNotes);
        return m;
    }
}
