package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * L3 题目对齐：坐席句 → 标准题号（2-gram 字符重叠 + 动作意图对齐）。
 *
 * <p>第一层字面对齐：实测阈值 0.35 可对齐真实文本 11/16 句；未对齐的 5 句恰为追问、
 * 本单话术表述差异题、标准题目表无此题的差异题，不强行归入。</p>
 *
 * <p>第二层动作意图对齐：字面未对齐、但命中解释/再确认动作词（"没听清/请问是/再确认"等）
 * 的坐席句，归到其前后最近的字面已对齐主单元，作为该单元的 RECONFIRM 动作。
 * 这类句子在账本里直接显示"第X题·再确认动作"，不再标"未对齐"，也不再单独建差异题单元。</p>
 */
@Component
public class QuestionAligner {

    public static final double THRESHOLD = 0.35;

    /** 解释/再确认动作词表：从 QuestionUnitBuilder 上提到对齐层，构建与对齐两处共用，避免漂移。 */
    public static final List<String> RECONFIRM_WORDS = List.of(
            "再确认", "明确答复", "需要得到", "重新确认", "解释一下", "请问是", "没有听清", "稍后再解释");

    /**
     * @param questionNo   字面命中的题号；字面未对齐时为 -1
     * @param questionName 字面命中的题名
     * @param accepted     字面是否达到阈值（语义不变，仍是纯 2-gram 结果）
     * @param intentQuestionNo 动作意图对齐归属的题号；未触发为 -1
     * @param intentName       动作意图归属的题名
     * @param intentType       动作类型（当前固定 RECONFIRM）
     */
    public record Alignment(int lineNo, String text, int questionNo, String questionName,
                            double score, boolean accepted,
                            int intentQuestionNo, String intentName, String intentType) {

        /** 兼容旧构造器：仅字面对齐、无动作意图归属。 */
        public Alignment(int lineNo, String text, int questionNo, String questionName,
                         double score, boolean accepted) {
            this(lineNo, text, questionNo, questionName, score, accepted, -1, "", "");
        }

        public boolean intentAligned() { return intentQuestionNo > 0; }

        /** 展示用归属题号：优先字面对齐，其次动作意图。 */
        public int displayQuestionNo() {
            return accepted ? questionNo : (intentAligned() ? intentQuestionNo : -1);
        }

        /** 展示用归属题名。 */
        public String displayQuestionName() {
            return accepted ? questionName : (intentAligned() ? intentName : questionName);
        }
    }

    public List<Alignment> align(NormalizedTranscript transcript,
                                 QuestionTemplateRenderer.RenderResult rendered) {
        List<NormalizedTranscript.Turn> agents = transcript.agentTurns();
        List<Alignment> literal = new ArrayList<>();
        for (NormalizedTranscript.Turn t : agents) {
            Set<String> grams = bigrams(t.text());
            double best = 0;
            QuestionTemplateRenderer.RenderedQuestion bestQ = null;
            for (QuestionTemplateRenderer.RenderedQuestion q : rendered.questions()) {
                Set<String> standard = bigrams(q.script());
                if (standard.isEmpty() || grams.isEmpty()) continue;
                int inter = 0;
                for (String g : grams) if (standard.contains(g)) inter++;
                double score = (double) inter / Math.max(1, Math.min(grams.size(), standard.size()));
                if (score > best) { best = score; bestQ = q; }
            }
            boolean ok = best >= THRESHOLD && bestQ != null;
            literal.add(new Alignment(t.originalLineNo(), t.text(),
                    ok ? bestQ.no() : -1, ok ? bestQ.name() : "未对齐/差异题", best, ok));
        }

        // 第二遍：动作意图对齐。主单元 = 字面已对齐的坐席句（按行号排序）。
        // 字面未对齐但命中动作词的句子，归到行号距离最近的主单元，标记为 RECONFIRM 动作。
        List<Alignment> anchors = literal.stream()
                .filter(Alignment::accepted)
                .sorted(Comparator.comparingInt(Alignment::lineNo))
                .toList();
        List<Alignment> out = new ArrayList<>();
        for (Alignment a : literal) {
            if (!a.accepted() && anchors != null && !anchors.isEmpty()
                    && RECONFIRM_WORDS.stream().anyMatch(a.text()::contains)) {
                Alignment host = anchors.stream()
                        .min(Comparator.comparingInt(x -> Math.abs(x.lineNo() - a.lineNo())))
                        .orElse(null);
                if (host != null) {
                    out.add(new Alignment(a.lineNo(), a.text(),
                            a.questionNo(), a.questionName(), a.score(), a.accepted(),
                            host.questionNo(), host.questionName(), "RECONFIRM"));
                    continue;
                }
            }
            out.add(a);
        }
        return out;
    }

    /** 中文按字符 2-gram；忽略空白与常见标点。 */
    public static Set<String> bigrams(String text) {
        String s = text == null ? "" : text.replaceAll("[\\s，。？！、；：,.;:!?（）()「」《》~～\\-]", "");
        Set<String> out = new HashSet<>();
        for (int i = 0; i + 2 <= s.length(); i++) out.add(s.substring(i, i + 2));
        return out;
    }
}
