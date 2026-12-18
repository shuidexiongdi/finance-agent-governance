package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * L4c 默认实现：离线可复现的语义对齐基线（词库 + 题目级多轮链）。
 *
 * <p>它证明「语义判定层」的接口、证据契约与门禁可以独立验收；
 * 真实 LLM 实现可在明确边界内替换它，但不得改变证据行号与规则编号约束。</p>
 */
@Component
public class RuleBasedSemanticAligner implements SemanticAligner {

    private static final Map<String, List<String>> LEXICON = new LinkedHashMap<>();
    static {
        LEXICON.put("CLEAR", List.of("嗯，是吧", "嗯，好", "嗯，是", "嗯，知道", "是", "对", "知道",
                "了解", "清楚", "好的", "嗯", "是的", "对，是的"));
        LEXICON.put("VAGUE", List.of("嗯，知道一部分", "知道一部分", "马马虎虎", "大概知道",
                "不太清楚", "说不好", "知道一点", "好像是"));
        LEXICON.put("NEGATIVE", List.of("不接受", "不了解", "不知道", "不是", "没有", "不清楚", "不行", "不"));
        LEXICON.put("UNCOOPERATIVE", List.of("行了行了别问了", "别问了", "不配合", "别再问"));
        LEXICON.put("NO_RESPONSE", List.of("（沉默）", "……"));
    }
    private static final List<String> RECORD_AS_CLEAR = List.of(
            "记录您了解", "勾选了解", "按了解", "记录为了解", "勾选为了解", "按肯定", "那就了解了");
    private static final Set<String> ALLOWED_RULES = Set.of("R02", "R06", "R07", "R17", "R18", "R19", "R20", "R21");

    @Override
    public String name() { return "OFFLINE_LEXICON"; }

    @Override
    public boolean llmBacked() { return false; }

    @Override
    public List<VerdictEvidence> align(NormalizedTranscript transcript, List<QuestionUnit> units) {
        List<VerdictEvidence> out = new ArrayList<>();
        Set<Integer> validLines = new LinkedHashSet<>();
        transcript.getTurns().forEach(t -> validLines.add(t.originalLineNo()));

        for (QuestionUnit unit : units) {
            // 话术语义等价候选：对齐分低于阈值但仍有实质重叠，「语义表达正确即可」
            if (unit.getAlignmentScore() >= 0.20 && unit.getAlignmentScore() < QuestionAligner.THRESHOLD
                    && unit.getAgentLineNo() > 0) {
                out.add(semantic("R06", unit.getAgentLineNo(), unit.getAgentScript(),
                        false, "话术表述差异但语义重叠（score=" + String.format("%.2f", unit.getAlignmentScore())
                                + "），按业务口径「语义表达正确即可」不判违规"));
            }
            for (QuestionUnit.Response r : unit.getResponses()) {
                String category = classify(r.text());
                boolean reconfirm = unit.getActions().stream().anyMatch(a -> a.lineNo() > r.lineNo());
                String agentAfter = agentTextAfter(transcript, r.lineNo());
                boolean recordedClear = RECORD_AS_CLEAR.stream().anyMatch(agentAfter::contains);

                if ("NEGATIVE".equals(category) && recordedClear) {
                    out.add(semantic("R17", r.lineNo(), r.text(), true,
                            "语义判定：否定应答「" + r.text() + "」被按了解记录（组合应答/否定变体）"));
                    out.add(semantic("R20", r.lineNo(), r.text(), true,
                            "语义判定：否定应答变体「" + r.text() + "」未按本人意愿重新确认"));
                } else if ("VAGUE".equals(category)) {
                    out.add(semantic("R18", r.lineNo(), r.text(), !reconfirm && recordedClear,
                            "语义判定：含糊应答「" + r.text() + "」"
                                    + (reconfirm ? "已解释/再确认（多轮链完整）" : "未见解释再确认动作")));
                }
                if (containsAny(r.text(), "我去存钱", "我去存款", "存钱的时候", "存款的时候")) {
                    out.add(semantic("R19", r.lineNo(), r.text(), !reconfirm,
                            "语义判定：销售误导场景陈述，需澄清是否理解购买的是保险"));
                }
                if (containsAny(r.text(), "他让我说", "她让我说", "我妈让我", "我爸让我", "旁边的人说")) {
                    out.add(semantic("R21", r.lineNo(), r.text(), !reconfirm,
                            "语义判定：他人引导应答，需重新确认本人回答"));
                }
                if (containsAny(r.text(), "旁人", "他告诉", "她告诉", "代答")) {
                    out.add(semantic("R02", r.lineNo(), r.text(), false,
                            "语义判定：疑似旁人代答，题目归属需人工/系统复核"));
                }
            }
        }
        // 证据契约硬约束：无行号、行号不在原文、规则不在语义白名单 → 丢弃
        return out.stream()
                .filter(e -> ALLOWED_RULES.contains(e.ruleId()))
                .filter(e -> e.lineNos() != null && !e.lineNos().isEmpty()
                        && validLines.containsAll(e.lineNos()))
                .toList();
    }

    public static String classify(String text) {
        if (text == null) return "UNKNOWN";
        String s = text.trim();
        for (String neg : LEXICON.get("NEGATIVE")) if (s.contains(neg)) return "NEGATIVE";
        for (String vag : LEXICON.get("VAGUE")) if (s.contains(vag)) return "VAGUE";
        for (String unc : LEXICON.get("UNCOOPERATIVE")) if (s.contains(unc)) return "UNCOOPERATIVE";
        for (String clr : LEXICON.get("CLEAR")) if (s.equals(clr) || s.contains(clr)) return "CLEAR";
        return "UNKNOWN";
    }

    private static VerdictEvidence semantic(String ruleId, int lineNo, String text,
                                            boolean violation, String reason) {
        return new VerdictEvidence(ruleId, VerdictEvidence.MODE_LLM_SEMANTIC,
                VerdictEvidence.LAYER_L4C, "语义对齐：" + reason,
                List.of(lineNo), null, text == null ? "" : text,
                violation, true, "L4c 语义判定项，带原始证据行号，独立门禁验收");
    }

    private static String agentTextAfter(NormalizedTranscript transcript, int lineNo) {
        return String.join(" ", transcript.agentTurns().stream()
                .filter(t -> t.originalLineNo() > lineNo)
                .map(NormalizedTranscript.Turn::text).toList());
    }

    private static boolean containsAny(String text, String... words) {
        if (text == null) return false;
        for (String w : words) if (text.contains(w)) return true;
        return false;
    }
}
