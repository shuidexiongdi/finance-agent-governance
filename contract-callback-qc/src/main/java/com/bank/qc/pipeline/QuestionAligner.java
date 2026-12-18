package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * L3 题目对齐：坐席句 → 标准题号（2-gram 字符重叠）。
 *
 * <p>实测阈值 0.35 可对齐真实文本 11/16 句；未对齐的 5 句恰为追问、
 * 本单话术表述差异题、标准题目表无此题的差异题，不强行归入。</p>
 */
@Component
public class QuestionAligner {

    public static final double THRESHOLD = 0.35;

    public record Alignment(int lineNo, String text, int questionNo, String questionName,
                            double score, boolean accepted) {}

    public List<Alignment> align(NormalizedTranscript transcript,
                                 QuestionTemplateRenderer.RenderResult rendered) {
        List<NormalizedTranscript.Turn> agents = transcript.agentTurns();
        List<Alignment> out = new ArrayList<>();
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
            out.add(new Alignment(t.originalLineNo(), t.text(),
                    ok ? bestQ.no() : -1, ok ? bestQ.name() : "未对齐/差异题", best, ok));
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
