package com.bank.qc.pipeline;

import com.bank.qc.engine.ResponseClassifier;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 控制变量实验台：把「反事实/控制变量识别缺陷」工程化为可重复执行的变异算子集。
 *
 * <p>当年识别引擎缺陷靠的是「只改一个变量，看结论是否合理变化」。
 * 本组件把这件事变成算子：每个算子只动一个输入维度，其余保持不变，
 * 然后比对引擎内部状态（轮次/分类/对齐/题序/绑定）是否按预期变化。
 * 预期不成立即登记为缺陷，并自动归因到输入/单元/词库/数据/架构层。</p>
 *
 * <p>纪律：变异只用于核实，不用于判定；本组件不产出 verdict。</p>
 */
@Component
public class ControlVariableLab {

    /** 任意位置的时间戳（原始文本行级删除用）。 */
    private static final java.util.regex.Pattern TIMESTAMP_ANY =
            java.util.regex.Pattern.compile("[（(]\\s*\\d+分\\d+秒[^）)]*[）)]\\s*");
    /** TranscriptNormalizer 把无角色标记的行登记为「L{行号} 原文」。 */
    private static final java.util.regex.Pattern UNCLASSIFIED_LINE =
            java.util.regex.Pattern.compile("^L(\\d+)\\s+(.*)$");

    public record Mutation(String id, String name, String hypothesis, String expectation,
                           String defectCode, String defectClass, String severity, String attribution) {}

    public record Outcome(String id, String name, String hypothesis, String expectation,
                          Map<String, Object> baseline, Map<String, Object> mutated,
                          boolean changed, boolean asExpected, String defectCode,
                          String defectClass, String severity, String attribution, String note) {}

    private final TranscriptNormalizer normalizer;
    private final QuestionTemplateRenderer renderer;
    private final QuestionAligner aligner;
    private final ResponseClassifier classifier;
    private final CaseBindingGate bindingGate;

    public ControlVariableLab(TranscriptNormalizer normalizer, QuestionTemplateRenderer renderer,
                              QuestionAligner aligner, ResponseClassifier classifier,
                              CaseBindingGate bindingGate) {
        this.normalizer = normalizer;
        this.renderer = renderer;
        this.aligner = aligner;
        this.classifier = classifier;
        this.bindingGate = bindingGate;
    }

    /** 算子清单：每条写清「改什么」「预期什么」「不成立说明什么」。 */
    public List<Mutation> mutations() {
        return List.of(
                new Mutation("STRIP_META", "剥离元信息行",
                        "元信息行不是对话内容，剥离后不应改变应答分类与题目对齐",
                        "分类计数与对齐句数不变（facts 允许变化）",
                        "D1-META-SENSITIVE", DefectDetectionProbe.C_DIALOGUE,
                        VerificationReport.SEV_ERROR, DiffAttributor.LAYER_INPUT),
                new Mutation("STRIP_TIMESTAMP", "剥离时间戳",
                        "时间戳不是话术，剥离后引擎内部状态应完全不变",
                        "全部指标与基线一致",
                        "D1-TS-SENSITIVE", DefectDetectionProbe.C_DIALOGUE,
                        VerificationReport.SEV_ERROR, DiffAttributor.LAYER_INPUT),
                new Mutation("DROP_ROLE_MARKERS", "去掉角色标记",
                        "无显式角色标记的行不得兜底为坐席发言",
                        "轮次降为 0（全部登记为不可判定）",
                        "D1-ROLE-FALLBACK", DefectDetectionProbe.C_DIALOGUE,
                        VerificationReport.SEV_ERROR, DiffAttributor.LAYER_INPUT),
                new Mutation("SWAP_ROLES", "坐席/客户角色互换",
                        "判定必须依赖角色；互换后坐席句与客户句数量应互换",
                        "agentTurns 与 customerTurns 互换，且指标发生变化",
                        "D3-ROLE-INSENSITIVE", DefectDetectionProbe.C_SEMANTIC,
                        VerificationReport.SEV_ERROR, DiffAttributor.LAYER_ARCHITECTURE),
                new Mutation("RESPONSE_ALL_CLEAR", "客户应答全部替换为明确应答",
                        "「知道」必须被判为明确应答",
                        "unknown=0 且 clear=customerTurns",
                        "D3-LEXICON-CLEAR", DefectDetectionProbe.C_SEMANTIC,
                        VerificationReport.SEV_ERROR, DiffAttributor.LAYER_LEXICON),
                new Mutation("RESPONSE_ALL_VAGUE", "客户应答全部替换为含糊应答",
                        "「知道一部分」必须被判为含糊应答",
                        "unknown=0 且 vague=customerTurns",
                        "D3-LEXICON-VAGUE", DefectDetectionProbe.C_SEMANTIC,
                        VerificationReport.SEV_ERROR, DiffAttributor.LAYER_LEXICON),
                new Mutation("REVERSE_TURNS", "轮次顺序反转",
                        "题目归属依赖出现顺序；反转后应检出题号逆序",
                        "基线存在 ≥2 个不同题号时，orderInversions>0",
                        "D1-ORDER-BLIND", DefectDetectionProbe.C_DIALOGUE,
                        VerificationReport.SEV_ERROR, DiffAttributor.LAYER_UNIT),
                new Mutation("TRUNCATE_HALF", "截断后半段轮次",
                        "输入变短应只减少轮次，不应产生越界证据或异常",
                        "轮次减少且无异常",
                        "D1-TRUNCATION", DefectDetectionProbe.C_DIALOGUE,
                        VerificationReport.SEV_INFO, DiffAttributor.LAYER_INPUT));
    }

    public List<Outcome> run(String rawTranscript, CaseBundle bundle) {
        String transcript = rawTranscript == null ? "" : rawTranscript;
        NormalizedTranscript base = normalizer.normalize(transcript);
        Map<String, Object> baseline = metrics(base, bundle);
        List<Outcome> out = new ArrayList<>();
        for (Mutation mu : mutations()) {
            String mutatedText = apply(mu.id(), transcript, base);
            NormalizedTranscript mutated = normalizer.normalize(mutatedText);
            Map<String, Object> m = metrics(mutated, bundle);
            boolean changed = !baseline.equals(m);
            String note = evaluate(mu.id(), baseline, m);
            boolean asExpected = note.startsWith("OK");
            out.add(new Outcome(mu.id(), mu.name(), mu.hypothesis(), mu.expectation(),
                    baseline, m, changed, asExpected, mu.defectCode(), mu.defectClass(),
                    asExpected ? VerificationReport.SEV_INFO : mu.severity(), mu.attribution(),
                    asExpected ? note.substring(2).trim() : note));
        }
        return out;
    }

    // ---------- 变异算子 ----------

    /**
     * 只改一个维度。
     *
     * <p>STRIP_META / STRIP_TIMESTAMP 直接在原始文本上做行级/正则删除，
     * 其余维度（角色、时间戳、其他元信息）保持原样；否则「只改一个变量」不成立，
     * 会把元信息丢失误判成时间戳敏感。</p>
     */
    private String apply(String id, String raw, NormalizedTranscript base) {
        List<NormalizedTranscript.Turn> turns = base.getTurns();
        return switch (id) {
            case "STRIP_META" -> stripMetaLines(raw, base);
            case "STRIP_TIMESTAMP" -> TIMESTAMP_ANY.matcher(raw).replaceAll("");
            case "DROP_ROLE_MARKERS" -> render(turns, false, true, false, null);
            case "SWAP_ROLES" -> render(turns, true, true, true, null);
            case "RESPONSE_ALL_CLEAR" -> render(turns, true, true, false, "知道");
            case "RESPONSE_ALL_VAGUE" -> render(turns, true, true, false, "知道一部分");
            case "REVERSE_TURNS" -> {
                List<NormalizedTranscript.Turn> reversed = new ArrayList<>(turns);
                java.util.Collections.reverse(reversed);
                yield render(reversed, true, true, false, null);
            }
            case "TRUNCATE_HALF" -> render(turns.subList(0, turns.size() / 2), true, true, false, null);
            default -> render(turns, true, true, false, null);
        };
    }

    /** 删除规范化层判定为元信息的原始行，其余原样保留。 */
    private static String stripMetaLines(String raw, NormalizedTranscript base) {
        java.util.Set<String> meta = new java.util.LinkedHashSet<>();
        for (String m : base.getMetaLines()) {
            if (!UNCLASSIFIED_LINE.matcher(m).matches()) meta.add(m.strip());
        }
        StringBuilder sb = new StringBuilder();
        for (String line : raw.split("\\R", -1)) {
            if (meta.contains(line.strip())) continue;
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** 按算子重建对照文本；customerOverride 非空时把所有客户句正文替换为该值。 */
    private static String render(List<NormalizedTranscript.Turn> turns, boolean withRole,
                                 boolean withTimestamp, boolean swapRoles, String customerOverride) {
        StringBuilder sb = new StringBuilder();
        for (NormalizedTranscript.Turn t : turns) {
            boolean agent = t.role() == NormalizedTranscript.Role.AGENT;
            if (swapRoles) agent = !agent;
            if (withRole) sb.append(agent ? "坐席：" : "客户：");
            if (withTimestamp && t.timestamp() != null && !t.timestamp().isBlank()) {
                sb.append(t.timestamp()).append(' ');
            }
            boolean isCustomer = t.role() == NormalizedTranscript.Role.CUSTOMER;
            sb.append(customerOverride != null && isCustomer ? customerOverride : t.text());
            sb.append('\n');
        }
        return sb.toString();
    }

    // ---------- 引擎内部状态度量 ----------

    private Map<String, Object> metrics(NormalizedTranscript n, CaseBundle bundle) {
        Map<String, Object> m = new LinkedHashMap<>();
        int unknown = 0, clear = 0, vague = 0, negative = 0, other = 0;
        for (NormalizedTranscript.Turn t : n.customerTurns()) {
            switch (classifier.classify(t.text()).primary) {
                case "UNKNOWN" -> unknown++;
                case "CLEAR" -> clear++;
                case "VAGUE" -> vague++;
                case "NEGATIVE" -> negative++;
                default -> other++;
            }
        }
        List<QuestionAligner.Alignment> alignments = bundle == null
                ? List.of() : aligner.align(n, renderer.render(bundle));
        long accepted = alignments.stream().filter(QuestionAligner.Alignment::accepted).count();
        int inversions = 0;
        int prev = -1;
        for (QuestionAligner.Alignment a : alignments.stream()
                .filter(QuestionAligner.Alignment::accepted)
                .sorted(Comparator.comparingInt(QuestionAligner.Alignment::lineNo)).toList()) {
            if (prev > 0 && a.questionNo() < prev) inversions++;
            prev = a.questionNo();
        }
        m.put("turns", n.getTurns().size());
        m.put("agentTurns", n.agentTurns().size());
        m.put("customerTurns", n.customerTurns().size());
        m.put("unknown", unknown);
        m.put("clear", clear);
        m.put("vague", vague);
        m.put("negative", negative);
        m.put("other", other);
        m.put("alignedTurns", (int) accepted);
        m.put("distinctQuestions", (int) alignments.stream()
                .filter(QuestionAligner.Alignment::accepted)
                .map(QuestionAligner.Alignment::questionNo).distinct().count());
        m.put("orderInversions", inversions);
        m.put("coverage", n.agentTurns().isEmpty() ? 0.0
                : round((double) accepted / n.agentTurns().size()));
        m.put("facts", n.getFacts());
        m.put("bindingDecision", bundle == null ? "N/A" : bindingGate.check(n, bundle).decision());
        return m;
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    // ---------- 预期判定：返回 "OK ..." 或 "不成立原因" ----------

    private static String evaluate(String id, Map<String, Object> base, Map<String, Object> m) {
        int unknown = intOf(m, "unknown");
        int customerTurns = intOf(m, "customerTurns");
        return switch (id) {
            case "STRIP_META" -> {
                boolean same = intOf(base, "unknown") == unknown
                        && intOf(base, "clear") == intOf(m, "clear")
                        && intOf(base, "vague") == intOf(m, "vague")
                        && intOf(base, "negative") == intOf(m, "negative")
                        && intOf(base, "alignedTurns") == intOf(m, "alignedTurns");
                yield same ? "OK 剥离元信息后分类与对齐保持不变"
                        : "剥离元信息改变了应答分类或题目对齐：输入噪声进入了判定（"
                        + "unknown " + intOf(base, "unknown") + "→" + unknown
                        + "，aligned " + intOf(base, "alignedTurns") + "→" + intOf(m, "alignedTurns") + "）";
            }
            case "STRIP_TIMESTAMP" -> base.equals(m)
                    ? "OK 剥离时间戳后引擎内部状态完全不变"
                    : "剥离时间戳改变了引擎内部状态：时间戳被并入正文参与判定";
            case "DROP_ROLE_MARKERS" -> intOf(m, "turns") == 0
                    ? "OK 无角色标记时轮次为 0，未兜底为坐席发言"
                    : "去掉角色标记后仍解析出 " + intOf(m, "turns") + " 个轮次：存在「非空行=坐席」兜底";
            case "SWAP_ROLES" -> {
                boolean swapped = intOf(base, "agentTurns") == intOf(m, "customerTurns")
                        && intOf(base, "customerTurns") == intOf(m, "agentTurns");
                yield swapped && !base.equals(m)
                        ? "OK 角色互换后坐席/客户轮次互换，判定依赖角色"
                        : "角色互换后轮次未互换或指标完全不变：判定对角色不敏感";
            }
            case "RESPONSE_ALL_CLEAR" -> (unknown == 0 && intOf(m, "clear") == customerTurns)
                    ? "OK 明确应答被正确分类"
                    : "「知道」未被判为明确应答：unknown=" + unknown + " clear=" + intOf(m, "clear")
                    + "/" + customerTurns;
            case "RESPONSE_ALL_VAGUE" -> (unknown == 0 && intOf(m, "vague") == customerTurns)
                    ? "OK 含糊应答被正确分类"
                    : "「知道一部分」未被判为含糊应答：unknown=" + unknown + " vague=" + intOf(m, "vague")
                    + "/" + customerTurns + "（词库缺口）";
            case "REVERSE_TURNS" -> {
                if (intOf(base, "distinctQuestions") < 2) {
                    yield "OK 基线可对齐题号不足 2 个，本算子不构成判据";
                }
                yield intOf(m, "orderInversions") > 0
                        ? "OK 轮次反转后检出 " + intOf(m, "orderInversions") + " 处题号逆序"
                        : "轮次反转后未检出题号逆序：题目归属对出现顺序不敏感";
            }
            case "TRUNCATE_HALF" -> intOf(m, "turns") < intOf(base, "turns")
                    ? "OK 截断后轮次由 " + intOf(base, "turns") + " 降为 " + intOf(m, "turns")
                    : "截断后轮次未减少，变异未生效";
            default -> "OK";
        };
    }

    private static int intOf(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number num ? num.intValue() : 0;
    }

    /** 供页面/接口展示的算子说明。 */
    public List<Map<String, Object>> catalog() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Mutation mu : mutations()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", mu.id());
            row.put("name", mu.name());
            row.put("hypothesis", mu.hypothesis());
            row.put("expectation", mu.expectation());
            row.put("defectCode", mu.defectCode());
            row.put("defectClass", mu.defectClass());
            row.put("severity", mu.severity());
            row.put("attribution", mu.attribution());
            out.add(row);
        }
        return out;
    }

    public static String formatMetrics(Map<String, Object> m) {
        return String.format(Locale.ROOT,
                "turns=%s agent=%s customer=%s unknown=%s clear=%s vague=%s negative=%s aligned=%s inversions=%s",
                m.get("turns"), m.get("agentTurns"), m.get("customerTurns"), m.get("unknown"),
                m.get("clear"), m.get("vague"), m.get("negative"), m.get("alignedTurns"),
                m.get("orderInversions"));
    }
}
