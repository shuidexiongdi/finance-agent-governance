package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L4b 系统数据核对：只依据 CaseBundle 权威值做确定性判定。
 *
 * <p>权威值缺失/脱敏时产出 MANUAL 证据（actionable=false），绝不自动判违规，
 * 也绝不让 LLM 猜测问卷作答、换证编码、回执日期等系统事实。</p>
 */
@Component
public class L4bSystemDataChecker {

    private static final Pattern DATE = Pattern.compile("(20\\d{2})[-年](\\d{1,2})[-月](\\d{1,2})");
    private static final Set<String> NO_AUTHORITY = Set.of(
            "验证信息", "出生日期", "身份证后四", "问卷勾选答案", "问卷作答", "本人签名标识",
            "保单类型标识", "电子/纸质保单标识", "附加健康险", "权益告知",
            "被保险人姓名", "销售人员姓名", "换证编码", "电子保单下载日期");
    private static final Set<String> SCRIPT_BASED = Set.of(
            "标准话术", "题3身份核对单元", "题级序列", "题8保障期间单元", "红线词表",
            "回访系统问卷话术", "完整确认用语", "题目覆盖结果");

    /** 已接入确定性比对器的规则 → 主权威字段；其余字段仅登记缺口，不阻断比对器。 */
    private static final java.util.Map<String, String> PRIMARY_FIELD = java.util.Map.of(
            "R16", "险种名称", "R22", "险种名称", "R25", "回执签收日",
            "R06", "回访系统问卷话术", "R07", "回访系统问卷话术");

    private final CaseBundleLoader loader;
    private final RuleJudgeMetadata metadata;

    public L4bSystemDataChecker(CaseBundleLoader loader, RuleJudgeMetadata metadata) {
        this.loader = loader;
        this.metadata = metadata;
    }

    public List<VerdictEvidence> check(NormalizedTranscript transcript, List<QuestionUnit> units) {
        return check(transcript, units, loader.get());
    }

    /**
     * 使用调用方指定的案例包做系统数据核对。
     *
     * <p>P0 修复：权威值必须来自本次选中的 CaseBundle；固定使用内置 loader 会导致
     * 「绑定通过但用另一单保单数据判定」的静默错误。</p>
     */
    public List<VerdictEvidence> check(NormalizedTranscript transcript, List<QuestionUnit> units,
                                       CaseBundle caseBundle) {
        CaseBundle bundle = caseBundle == null ? loader.get() : caseBundle;
        List<VerdictEvidence> out = new ArrayList<>();
        for (RuleJudgeMetadata.Entry e : metadata.byLayer("L4b")) {
            String primary = PRIMARY_FIELD.get(e.id);
            if (primary == null) {
                List<String> missing = e.requiredData.stream().filter(r -> !hasAuthority(bundle, r)).toList();
                out.add(manual(e.id, missing.isEmpty() ? "权威数据未接入比对器，转人工确认"
                        : "数据缺口：" + String.join("、", missing) + "；需系统接口提供，不得由 LLM 补全"));
                continue;
            }
            if (!hasAuthority(bundle, primary)) {
                out.add(manual(e.id, "主权威字段缺失：" + primary + "；不得由 LLM 补全"));
                continue;
            }
            out.addAll(switch (e.id) {
                case "R16", "R22" -> checkProductName(transcript, units, bundle, e.id);
                case "R25" -> checkReceiptDate(transcript, bundle);
                case "R06", "R07" -> checkScriptCoverage(units, e.id);
                default -> List.of(manual(e.id, "权威值已具备但尚未接入确定性比对器，转人工确认"));
            });
        }
        for (RuleJudgeMetadata.Entry e : metadata.byLayer("MANUAL")) {
            out.add(manual(e.id, "规则需补数据转人工：" + String.join("、", e.requiredData)));
        }
        return out;
    }

    /** 字段是否有非脱敏、非空、未截断的权威值。 */
    public boolean hasAuthority(CaseBundle bundle, String required) {
        if (SCRIPT_BASED.contains(required)) return true;
        if (NO_AUTHORITY.contains(required)) return false;
        String value = bundle.policyData.get(required);
        if (value == null || value.isBlank() || "（空）".equals(value)) return false;
        return bundle.maskWhitelist.stream().noneMatch(value::contains);
    }

    /** 险种名称逐字比对：仅限会念出险种名的题（2/3/8/11），避免「保险责任」等通名误伤。 */
    private List<VerdictEvidence> checkProductName(NormalizedTranscript t, List<QuestionUnit> units,
                                                    CaseBundle b, String ruleId) {
        String expected = b.systemValue("险种名称");
        if (expected == null) return List.of(manual(ruleId, "系统险种名称缺失"));
        java.util.Set<Integer> productQuestionLines = new java.util.HashSet<>();
        if (units != null) {
            units.stream().filter(u -> u.getNo() == 2 || u.getNo() == 3 || u.getNo() == 8 || u.getNo() == 11)
                    .filter(u -> u.getAgentLineNo() > 0)
                    .forEach(u -> productQuestionLines.add(u.getAgentLineNo()));
        }
        List<VerdictEvidence> out = new ArrayList<>();
        for (NormalizedTranscript.Turn a : t.agentTurns()) {
            if (!productQuestionLines.contains(a.originalLineNo())) continue;
            if (a.text().contains(expected)) continue;
            if (!a.text().contains("保险") && !a.text().contains("寿险")) continue;
            out.add(new VerdictEvidence(ruleId, VerdictEvidence.MODE_SYSTEM_DATA,
                    VerdictEvidence.LAYER_L4B, "坐席提到的险种与系统险种名称不一致",
                    List.of(a.originalLineNo()), expected, clip(a.text(), 80),
                    true, true, "L4b 系统数据比对，权威值=" + expected));
        }
        return out;
    }

    /** 回执签收日期比对：客户问下载日期后坐席回答的日期必须等于系统回执签收日。 */
    private List<VerdictEvidence> checkReceiptDate(NormalizedTranscript t, CaseBundle b) {
        String receipt = b.systemValue("回执签收日");
        if (receipt == null) return List.of(manual("R25", "回执签收日缺失"));
        List<NormalizedTranscript.Turn> turns = t.getTurns();
        List<VerdictEvidence> out = new ArrayList<>();
        for (int i = 0; i < turns.size(); i++) {
            NormalizedTranscript.Turn u = turns.get(i);
            if (u.role() != NormalizedTranscript.Role.CUSTOMER) continue;
            String s = u.text();
            if (!s.contains("电子保单发送日期") && !s.contains("电子保单下载日期")
                    && !s.contains("什么时候能下载电子保单")) continue;
            for (int j = i + 1; j < turns.size(); j++) {
                NormalizedTranscript.Turn a = turns.get(j);
                if (a.role() != NormalizedTranscript.Role.AGENT) continue;
                Matcher m = DATE.matcher(a.text());
                if (m.find()) {
                    String actual = m.group(1) + "-" + String.format("%02d", Integer.parseInt(m.group(2)))
                            + "-" + String.format("%02d", Integer.parseInt(m.group(3)));
                    if (!receipt.equals(actual)) {
                        out.add(new VerdictEvidence("R25", VerdictEvidence.MODE_SYSTEM_DATA,
                                VerdictEvidence.LAYER_L4B, "坐席告知的日期与系统回执签收日不一致",
                                List.of(u.originalLineNo(), a.originalLineNo()), receipt, actual,
                                true, true, "系统回执签收日=" + receipt));
                    }
                }
                break;
            }
        }
        return out;
    }

    /** 话术完整性：题目覆盖率过低只给人工提示，不自动判违规（话术可能跟单走有差异）。 */
    private List<VerdictEvidence> checkScriptCoverage(List<QuestionUnit> units, String ruleId) {
        if (units == null || units.isEmpty()) return List.of(manual(ruleId, "无题目级单元"));
        long aligned = units.stream().filter(QuestionUnit::aligned).count();
        double coverage = (double) aligned / Math.max(1, units.stream().filter(u -> u.getNo() > 0).count());
        if (coverage >= 0.5) return List.of();
        List<Integer> lines = units.stream().filter(u -> u.getAgentLineNo() > 0)
                .map(QuestionUnit::getAgentLineNo).toList();
        return List.of(new VerdictEvidence(ruleId, VerdictEvidence.MODE_MANUAL,
                VerdictEvidence.LAYER_MANUAL, "题目覆盖率=" + String.format("%.2f", coverage)
                + "，需与系统问卷话术人工比对", lines, null, null, false, false,
                "覆盖率不足不构成自动违规证据"));
    }

    private static VerdictEvidence manual(String ruleId, String reason) {
        return new VerdictEvidence(ruleId, VerdictEvidence.MODE_MANUAL,
                VerdictEvidence.LAYER_MANUAL, "权威数据未到位", List.of(), null, null,
                false, false, reason);
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
