package com.bank.qc.pipeline;

import com.bank.qc.engine.ResponseClassifier;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L3 判定单元构建器：生成 QuestionUnit 序列，替代「文本行」作为最小判定单元。
 *
 * <p>每个单元含：题号、渲染后标准话术、坐席实际话术、客户应答序列、
 * 解释/再确认动作、勾选结果（部分快照）、证据行号、对齐置信度。</p>
 */
@Component
public class QuestionUnitBuilder {

    /**
     * 解释/再确认动作词表：已上提到对齐层 {@link QuestionAligner#RECONFIRM_WORDS}。
     * 此处保留别名，供单元构建与缺陷识别探针共用，避免两处漂移。
     */
    public static final List<String> RECONFIRM_WORDS = QuestionAligner.RECONFIRM_WORDS;

    private final QuestionTemplateRenderer renderer;
    private final QuestionAligner aligner;
    private final ResponseClassifier classifier;
    private final CaseBundleLoader loader;

    public QuestionUnitBuilder(QuestionTemplateRenderer renderer, QuestionAligner aligner,
                               ResponseClassifier classifier, CaseBundleLoader loader) {
        this.renderer = renderer;
        this.aligner = aligner;
        this.classifier = classifier;
        this.loader = loader;
    }

    public List<QuestionUnit> build(NormalizedTranscript transcript, Diagnostics diagnostics) {
        return build(transcript, diagnostics, loader.get());
    }

    /**
     * 使用调用方指定的案例包构建题目单元。
     *
     * <p>P0 修复：多案例场景下题目对齐基准必须跟随本次选中的 CaseBundle，
     * 不能固定使用内置 loader，否则会用另一单的标准话术对齐当前录音。</p>
     */
    public List<QuestionUnit> build(NormalizedTranscript transcript, Diagnostics diagnostics,
                                    CaseBundle bundle) {
        CaseBundle effective = bundle == null ? loader.get() : bundle;
        QuestionTemplateRenderer.RenderResult rendered = renderer.render(effective);
        List<QuestionAligner.Alignment> alignments = aligner.align(transcript, rendered);
        List<NormalizedTranscript.Turn> turns = transcript.getTurns();

        List<QuestionUnit> units = new ArrayList<>();
        // 题号 -> 该题最佳坐席话术锚点；锚点行是「下一道标准题」的边界，
        // 多轮链只允许吞并同题的追问/再确认句，不得把下一题的应答并进上一题。
        Map<Integer, QuestionAligner.Alignment> bestByQuestion = new LinkedHashMap<>();
        Map<Integer, Integer> anchorQuestion = new LinkedHashMap<>();
        for (QuestionTemplateRenderer.RenderedQuestion q : rendered.questions()) {
            QuestionAligner.Alignment best = alignments.stream()
                    .filter(a -> a.accepted() && a.questionNo() == q.no())
                    .max(Comparator.comparingDouble(QuestionAligner.Alignment::score))
                    .orElse(null);
            if (best != null) {
                bestByQuestion.put(q.no(), best);
                anchorQuestion.put(best.lineNo(), q.no());
            }
        }
        for (QuestionTemplateRenderer.RenderedQuestion q : rendered.questions()) {
            QuestionAligner.Alignment best = bestByQuestion.get(q.no());
            QuestionUnit unit = best == null
                    ? new QuestionUnit(q.no(), q.name(), q.script(), q.verbatim())
                    : new QuestionUnit(q.no(), q.name(), q.script(), q.verbatim(),
                        best.text(), best.lineNo(), best.score());
            // 截图勾选只是部分快照，标注来源，不得当作完整问卷作答权威值。
            unit.setChecked(q.checked());
            if (best != null) attachResponsesAndActions(unit, turns, best.lineNo(), anchorQuestion);
            units.add(unit);
        }
        // 已被主单元吸收为再确认/追问动作的坐席行，不再单独建差异题单元，
        // 否则同一句坐席话及其客户应答会同时出现在主单元和差异题单元（如 L11/L12 双计）。
        java.util.Set<Integer> absorbedAgentLines = new java.util.HashSet<>();
        for (QuestionUnit u : units) {
            for (QuestionUnit.Action ac : u.getActions()) {
                absorbedAgentLines.add(ac.lineNo());
            }
        }
        // 未对齐坐席句登记为追问/差异题，不强行归入标准题。
        // 字面未对齐但已由对齐层动作意图归并的句子，不再单独建差异题单元。
        int diffNo = -1;
        for (QuestionAligner.Alignment a : alignments) {
            if (a.accepted()) continue;
            if (a.intentAligned()) continue;
            if (absorbedAgentLines.contains(a.lineNo())) continue;
            QuestionUnit diff = new QuestionUnit(diffNo--, "差异题/追问", "", "",
                    a.text(), a.lineNo(), a.score());
            diff.setDifferenceQuestion(true);
            attachResponsesAndActions(diff, turns, a.lineNo(), anchorQuestion);
            units.add(diff);
        }

        if (diagnostics != null) {
            for (QuestionAligner.Alignment a : alignments) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("lineNo", a.lineNo());
                row.put("text", a.text());
                row.put("questionNo", a.questionNo());
                row.put("questionName", a.questionName());
                row.put("score", a.score());
                row.put("accepted", a.accepted());
                diagnostics.getQuestionAlignment().add(row);
            }
            diagnostics.getParsing().put("questionUnits", units.size());
            diagnostics.getParsing().put("alignedQuestions",
                    alignments.stream().filter(QuestionAligner.Alignment::accepted).count());
            diagnostics.getParsing().put("differenceQuestions",
                    units.stream().filter(QuestionUnit::isDifferenceQuestion).count());
            diagnostics.getParsing().put("placeholderDistribution",
                    renderer.placeholderDistribution(effective).keySet());
            diagnostics.getParsing().put("missingPlaceholders", rendered.missingPlaceholders());
            diagnostics.getQuestionAlignment().addAll(units.stream().map(QuestionUnit::snapshot).toList());
        }
        return units;
    }

    /** 题目级多轮链：坐席问 → 客户应答序列 → 解释/再确认动作 → 再确认后的应答。 */
    private void attachResponsesAndActions(QuestionUnit unit,
                                           List<NormalizedTranscript.Turn> turns, int agentLineNo,
                                           Map<Integer, Integer> anchorQuestion) {
        int idx = -1;
        for (int i = 0; i < turns.size(); i++) {
            if (turns.get(i).originalLineNo() == agentLineNo) { idx = i; break; }
        }
        if (idx < 0) return;
        List<Integer> responseLines = new ArrayList<>();
        for (int i = idx + 1; i < turns.size(); i++) {
            NormalizedTranscript.Turn t = turns.get(i);
            if (t.role() == NormalizedTranscript.Role.AGENT) {
                Integer anchored = anchorQuestion.get(t.originalLineNo());
                if (anchored != null && anchored != unit.getNo()) break;
                boolean reconfirm = RECONFIRM_WORDS.stream().anyMatch(t.text()::contains);
                if (reconfirm && !responseLines.isEmpty()) {
                    unit.addAction(new QuestionUnit.Action(t.originalLineNo(), t.text(), "RECONFIRM"));
                    // 解释/再确认后客户仍可应答本题：「含糊 → 再确认 → 明确应答」链不能在这里断掉
                    continue;
                }
                break;
            }
            ResponseClassifier.Classification c = classifier.classify(t.text());
            unit.addResponse(new QuestionUnit.Response(t.originalLineNo(), t.text(), c.primary));
            responseLines.add(t.originalLineNo());
        }
    }
}
