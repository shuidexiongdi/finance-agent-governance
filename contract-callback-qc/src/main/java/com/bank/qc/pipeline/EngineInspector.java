package com.bank.qc.pipeline;

import com.bank.qc.engine.QcRuleCatalog;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.engine.ResponseClassifier;
import com.bank.qc.model.QcResult;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 阶段 1 一等产物：常驻可观测性探针。
 *
 * <p>把「识别过程 6 步」中的第 1/2/3 步固化为 Diagnostics：
 * 解析轮次、应答分类、锚点命中位置、清洗前后控制变量、案例绑定结果。
 * 本组件不改判定结论，只让「机器看到的」可见、可回放、可回归。</p>
 */
@Component
public class EngineInspector {

    private final QcRuleEngine legacyEngine;
    private final QcRuleCatalog catalog;
    private final ResponseClassifier classifier;
    private final TranscriptNormalizer normalizer;
    private final CaseBindingGate bindingGate;
    private final CaseBundleLoader bundleLoader;

    public EngineInspector(QcRuleEngine legacyEngine, QcRuleCatalog catalog,
                           ResponseClassifier classifier, TranscriptNormalizer normalizer,
                           CaseBindingGate bindingGate, CaseBundleLoader bundleLoader) {
        this.legacyEngine = legacyEngine;
        this.catalog = catalog;
        this.classifier = classifier;
        this.normalizer = normalizer;
        this.bindingGate = bindingGate;
        this.bundleLoader = bundleLoader;
    }

    public Diagnostics inspect(String rawTranscript) {
        NormalizedTranscript n = normalizer.normalize(rawTranscript);
        return inspect(n, rawTranscript);
    }

    public Diagnostics inspect(NormalizedTranscript n, String rawTranscript) {
        return inspect(n, rawTranscript, bundleLoader.get());
    }

    /** 使用本次选中的案例包生成诊断（绑定结果、权威基准与缺口登记都跟随该案例包）。 */
    public Diagnostics inspect(NormalizedTranscript n, String rawTranscript, CaseBundle caseBundle) {
        Diagnostics d = new Diagnostics();
        CaseBundle bundle = caseBundle == null ? bundleLoader.get() : caseBundle;

        // ① 解析与判定单元可观测
        Map<String, Object> parsing = d.getParsing();
        parsing.put("totalLines", n.getTotalLines());
        parsing.put("turns", n.getTurns().size());
        parsing.put("agentTurns", n.agentTurns().size());
        parsing.put("customerTurns", n.customerTurns().size());
        parsing.put("metaLines", n.getMetaLines().size());
        parsing.put("facts", n.getFacts());
        parsing.put("unit", "QuestionUnit(L3) / 本探针为 L1 轮次视图");
        parsing.put("turnsDetail", n.turnSnapshot());

        // ② 应答分类（词库轨）
        for (NormalizedTranscript.Turn t : n.customerTurns()) {
            ResponseClassifier.Classification c = classifier.classify(t.text());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("lineNo", t.originalLineNo());
            row.put("text", t.text());
            row.put("primary", c.primary);
            row.put("types", c.types);
            row.put("combined", c.combined);
            row.put("handling", c.handling);
            row.put("evidence", c.evidence);
            d.getClassifications().add(row);
        }

        // ③ 锚点命中位置（含原始行号），暴露「话题词当违规证据词」的串台
        for (QcRuleCatalog.DeductionRule rule : catalog.rules()) {
            int hits = 0;
            for (NormalizedTranscript.Turn t : n.getTurns()) {
                for (String anchor : rule.anchors()) {
                    if (anchor == null || anchor.isBlank()) continue;
                    if (!t.text().toLowerCase(Locale.ROOT).contains(anchor.toLowerCase(Locale.ROOT))) continue;
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("ruleId", rule.id());
                    row.put("anchor", anchor);
                    row.put("lineNo", t.originalLineNo());
                    row.put("role", t.role().name());
                    row.put("text", clip(t.text(), 80));
                    d.getAnchorHits().add(row);
                    if (++hits >= 5) break;
                }
                if (hits >= 5) break;
            }
        }

        // ④ 控制变量：原始 vs 去时间戳/去元信息
        QcResult raw = legacyEngine.inspect(rawTranscript);
        QcResult cleaned = legacyEngine.inspect(rebuild(n));
        Map<String, Object> cmp = d.getCleaningComparison();
        cmp.put("rawVerdict", raw.getVerdict());
        cmp.put("cleanedVerdict", cleaned.getVerdict());
        cmp.put("rawDeduction", raw.getDeduction());
        cmp.put("cleanedDeduction", cleaned.getDeduction());
        cmp.put("rawIssues", raw.getIssues().size());
        cmp.put("cleanedIssues", cleaned.getIssues().size());
        List<String> rawCats = raw.getResponseCategories() == null ? List.of() : raw.getResponseCategories();
        List<String> cleanedCats = cleaned.getResponseCategories() == null ? List.of() : cleaned.getResponseCategories();
        cmp.put("rawUnknownCategories", countUnknown(rawCats));
        cmp.put("cleanedUnknownCategories", countUnknown(cleanedCats));
        // 明细清单：账本步骤3据此展开「具体哪几条未分类」，不只给一个计数。
        cmp.put("rawCategoriesAll", rawCats);
        cmp.put("cleanedCategoriesAll", cleanedCats);
        cmp.put("rawUnknownDetails", rawCats.stream().filter(s -> s != null && s.contains("UNKNOWN")).toList());
        cmp.put("cleanedUnknownDetails", cleanedCats.stream().filter(s -> s != null && s.contains("UNKNOWN")).toList());
        cmp.put("classificationChangedByCleaning",
                !java.util.Objects.equals(rawCats, cleanedCats));
        cmp.put("verdictChangedByCleaning", !java.util.Objects.equals(raw.getVerdict(), cleaned.getVerdict()));

        // ⑤ 案例绑定结果
        BindingResult binding = bindingGate.check(n, bundle);
        Map<String, Object> bm = d.getBinding();
        bm.put("accepted", binding.accepted());
        bm.put("decision", binding.decision());
        bm.put("caseId", binding.caseId());
        bm.put("bundleFingerprint", binding.bundleFingerprint());
        bm.put("mismatches", binding.mismatches());
        bm.put("matched", binding.matched());
        bm.put("unobservable", binding.unobservable());
        bm.put("whitelisted", binding.whitelisted());
        bm.put("manualConflicts", binding.manualConflicts());
        bm.put("reason", binding.reason());

        // ⑥ 权威基准与缺口登记
        d.getParsing().put("standardQuestions", bundle.standardQuestions.size());
        d.getParsing().put("policyFields", bundle.policyData.size());
        for (String gap : bundle.dataGaps) d.getGapNotes().add("数据缺口：" + gap);
        for (CaseBundle.QualityConflict c : bundle.qualityConflicts) {
            d.getGapNotes().add("口径冲突 " + c.id + "：" + c.field + " → " + c.resolution);
        }
        return d;
    }

    private static int countUnknown(List<String> categories) {
        if (categories == null) return 0;
        return (int) categories.stream().filter(s -> s.contains("UNKNOWN")).count();
    }

    /** 用规范化轮次重建无时间戳/无元信息的对照文本。 */
    public static String rebuild(NormalizedTranscript n) {
        List<String> lines = new ArrayList<>();
        for (NormalizedTranscript.Turn t : n.getTurns()) {
            lines.add((t.role() == NormalizedTranscript.Role.AGENT ? "坐席：" : "客户：") + t.text());
        }
        return String.join("\n", lines);
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
