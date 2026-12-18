package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 阶段 1 差异归因引擎：引擎轨 vs 基准轨双轨对照，归因到输入/单元/词库/数据/架构层，
 * 并自动生成回归用例建议（接 EvalSet.fingerprint() + EvalGate 逐例回归）。
 */
@Component
public class DiffAttributor {

    public static final String LAYER_INPUT = "INPUT";
    public static final String LAYER_UNIT = "UNIT";
    public static final String LAYER_LEXICON = "LEXICON";
    public static final String LAYER_DATA = "DATA";
    public static final String LAYER_ARCHITECTURE = "ARCHITECTURE";

    /** 只有全文锚点提示、无证据行号的规则，差异属于数据层而非词库层。 */
    private static final Set<String> SYSTEM_DATA_RULES = Set.of(
            "R01", "R02", "R04", "R05", "R06", "R07", "R15", "R16", "R22");

    public List<Diagnostics.Diff> attribute(Diagnostics d,
                                            String engineVerdict, String baselineVerdict,
                                            List<String> engineHits, List<String> baselineHits) {
        List<Diagnostics.Diff> diffs = new ArrayList<>();
        if (!java.util.Objects.equals(engineVerdict, baselineVerdict)) {
            diffs.add(new Diagnostics.Diff(LAYER_ARCHITECTURE, "verdict",
                    engineVerdict, baselineVerdict,
                    "结论层差异：引擎判定与独立标注基准不一致，需回溯判定单元与数据源",
                    "diag-verdict-" + safe(baselineVerdict)));
        }
        Set<String> engine = new LinkedHashSet<>(engineHits == null ? List.of() : engineHits);
        Set<String> baseline = new LinkedHashSet<>(baselineHits == null ? List.of() : baselineHits);
        for (String rule : engine) {
            if (baseline.contains(rule)) continue;
            diffs.add(new Diagnostics.Diff(attributionLayer(d, rule), rule, "命中", "未命中",
                    SYSTEM_DATA_RULES.contains(rule)
                            ? "系统数据类规则被话题词锚点误触发，缺权威数据"
                            : "词库/判定单元误命中，需检查锚点边界与题目级约束",
                    "diag-fp-" + rule));
        }
        for (String rule : baseline) {
            if (engine.contains(rule)) continue;
            diffs.add(new Diagnostics.Diff(LAYER_UNIT, rule, "未命中", "命中",
                    "漏判：判定单元未覆盖该规则的题目级/多轮语义", "diag-fn-" + rule));
        }
        // 清洗前后变化归因到输入层
        Object changed = d.getCleaningComparison().get("classificationChangedByCleaning");
        if (Boolean.TRUE.equals(changed)) {
            diffs.add(new Diagnostics.Diff(LAYER_INPUT, "normalization", "原始", "规范化",
                    "时间戳/元信息并入正文改变了应答分类，属输入契约缺陷", "diag-input-normalization"));
        }
        // 案例绑定失败属数据层
        if (Boolean.FALSE.equals(d.getBinding().get("accepted"))) {
            diffs.add(new Diagnostics.Diff(LAYER_DATA, "case-binding",
                    String.valueOf(d.getBinding().get("decision")), "ACCEPT",
                    "案例绑定失败必须 fail-closed，不得用另一张单的权威数据判定", "diag-binding-mismatch"));
        }
        for (Diagnostics.Diff diff : diffs) d.addDiff(diff);
        return diffs;
    }

    /** 依据锚点命中是否落在元信息行/话题词，区分输入层与词库层。 */
    private static String attributionLayer(Diagnostics d, String rule) {
        if (SYSTEM_DATA_RULES.contains(rule)) return LAYER_DATA;
        for (Map<String, Object> hit : d.getAnchorHits()) {
            if (!rule.equals(hit.get("ruleId"))) continue;
            Object lineNo = hit.get("lineNo");
            Object anchor = hit.get("anchor");
            if (anchor != null && String.valueOf(anchor).length() <= 2) return LAYER_LEXICON;
            if (lineNo instanceof Integer n && n <= 3) return LAYER_INPUT;
        }
        return LAYER_LEXICON;
    }

    private static String safe(String s) { return s == null ? "none" : s.toLowerCase(); }
}
