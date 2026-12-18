package com.bank.qc.pipeline;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一步「可自证的识别过程」。
 *
 * <p>旧 trace 只记录「检查对象 / 产物 / 结论」，只能看到结果，看不到「怎么识别、凭什么正确」。
 * 本模型把每一步拆成可审阅的 6 要素：权威输入、判定准则、证据检查点、结论、正确性保证、可证伪条件。
 * 任何一步缺一项，都不算「显式化」。</p>
 *
 * <p>纪律：识别步骤一律是确定性对照，不把权威值交给 LLM 推断（llmRole=NONE）。</p>
 */
public final class RecognitionStep {

    public static final String SCHEMA_VERSION = "recognition-step/1.0";
    public static final String LLM_ROLE_NONE = "NONE";

    /** 本步靠什么保证结论可靠。 */
    public enum Guarantee {
        DETERMINISTIC_RECOMPUTE("同一输入重算，结果必须一致"),
        AUTHORITY_BACKREF("期望值只来自本单保单/话术，不靠猜"),
        CROSS_VALIDATION("用独立信号互相印证，不只靠一个来源"),
        CONTROL_VARIABLE("一次只改一个条件，看结果是否按预期变化"),
        FAIL_CLOSED("拿不准（证据不足/跨单/口径不明）就不放行，不硬判"),
        TRACEABILITY("每个结论都能点回原文行复核");

        private final String desc;

        Guarantee(String desc) { this.desc = desc; }

        public String desc() { return desc; }
    }

    /** 一个具体的核对点：拿什么跟什么比、看到什么、判定什么。 */
    public record Checkpoint(String id, String criterion, String expected, String observed,
                             String outcome, List<Integer> lineNos, String evidence) {
        public Checkpoint {
            lineNos = lineNos == null ? List.of() : List.copyOf(lineNos);
            criterion = criterion == null ? "" : criterion;
            expected = expected == null ? "" : expected;
            observed = observed == null ? "" : observed;
            outcome = outcome == null ? "" : outcome;
            evidence = evidence == null ? "" : evidence;
        }

        public Map<String, Object> snapshot() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("criterion", criterion);
            m.put("expected", expected);
            m.put("observed", observed);
            m.put("outcome", outcome);
            m.put("lineNos", lineNos);
            m.put("evidence", evidence);
            return m;
        }
    }

    /**
     * 用例级明细表：本步在当前这一单上实际看到的逐项产物。
     * 与 checkpoints（统计判断）互补——这里放「32 轮到底长什么样」而不是「32 轮」这个数字。
     */
    public record CaseTable(String title, String note, List<String> columns, List<List<String>> rows) {
        public CaseTable {
            note = note == null ? "" : note;
            columns = columns == null ? List.of() : List.copyOf(columns);
            rows = rows == null ? List.of() : rows.stream()
                    .map(r -> r == null ? List.<String>of() : List.copyOf(r)).toList();
        }

        public Map<String, Object> snapshot() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("title", title);
            m.put("note", note);
            m.put("columns", columns);
            m.put("rows", rows);
            return m;
        }
    }

    private final String step;
    private final String phase;
    private final String name;
    private final String question;
    private final String authority;
    private final List<String> inputs;
    private final String method;
    private final List<Checkpoint> checkpoints;
    private final List<CaseTable> caseEvidence;
    private final String conclusion;
    private final List<Guarantee> guarantees;
    private final String falsifier;
    private final List<String> findingCodes;
    private final String llmRole;

    public RecognitionStep(String step, String phase, String name, String question,
                           String authority, List<String> inputs, String method,
                           List<Checkpoint> checkpoints, List<CaseTable> caseEvidence,
                           String conclusion, List<Guarantee> guarantees, String falsifier,
                           List<String> findingCodes) {
        this.step = step == null ? "" : step;
        this.phase = phase == null ? "" : phase;
        this.name = name == null ? "" : name;
        this.question = question == null ? "" : question;
        this.authority = authority == null ? "" : authority;
        this.inputs = inputs == null ? List.of() : List.copyOf(inputs);
        this.method = method == null ? "" : method;
        this.checkpoints = checkpoints == null ? List.of() : List.copyOf(checkpoints);
        this.caseEvidence = caseEvidence == null ? List.of() : List.copyOf(caseEvidence);
        this.conclusion = conclusion == null ? "" : conclusion;
        this.guarantees = guarantees == null ? List.of() : List.copyOf(guarantees);
        this.falsifier = falsifier == null ? "" : falsifier;
        this.findingCodes = findingCodes == null ? List.of() : List.copyOf(findingCodes);
        this.llmRole = LLM_ROLE_NONE;
    }

    public String step() { return step; }
    public String phase() { return phase; }
    public String name() { return name; }
    public String question() { return question; }
    public String authority() { return authority; }
    public String method() { return method; }
    public String conclusion() { return conclusion; }
    public String falsifier() { return falsifier; }
    public List<String> inputs() { return inputs; }
    public List<Checkpoint> checkpoints() { return checkpoints; }
    public List<CaseTable> caseEvidence() { return caseEvidence; }
    public List<Guarantee> guarantees() { return guarantees; }
    public List<String> findingCodes() { return findingCodes; }
    public String llmRole() { return llmRole; }

    /** 本步结果：未通过 / 通过（有说明）/ 通过，供人一眼分辨。 */
    public String status() {
        for (Checkpoint c : checkpoints) {
            String o = c.outcome();
            if (o.contains("不通过") || o.contains("不满足") || o.contains("证伪") || o.contains("不符合")) {
                return "未通过";
            }
        }
        for (Checkpoint c : checkpoints) {
            if (c.outcome().contains("已解释") || c.outcome().contains("说明")) return "通过 · 有说明";
        }
        return "通过";
    }

    /**
     * 供人阅读的结论：未通过时必须带上「为什么」，不能只写「详见缺陷清单」。
     * blockerHint 由外部按本步关联缺陷码兑换成人话标题后传入。
     */
    public String displayConclusion(String blockerHint) {
        if (!"未通过".equals(status())) return conclusion;
        if (blockerHint != null && !blockerHint.isBlank() && !conclusion.contains(blockerHint)) {
            return conclusion + "；原因：" + blockerHint;
        }
        return conclusion + "；原因：本步核对点未全部通过，展开下方核对表与用例明细查看具体项";
    }

    /** 6 要素齐全才算「如何识别 + 保证正确」被显式化。 */
    public boolean selfContained() {
        return !step.isBlank() && !phase.isBlank() && !question.isBlank()
                && !authority.isBlank() && !inputs.isEmpty() && !method.isBlank()
                && !checkpoints.isEmpty() && !conclusion.isBlank()
                && !guarantees.isEmpty() && !falsifier.isBlank()
                && LLM_ROLE_NONE.equals(llmRole);
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaVersion", SCHEMA_VERSION);
        m.put("step", step);
        m.put("phase", phase);
        m.put("name", name);
        m.put("question", question);
        m.put("authority", authority);
        m.put("inputs", inputs);
        m.put("method", method);
        m.put("checkpoints", checkpoints.stream().map(Checkpoint::snapshot).toList());
        m.put("caseEvidence", caseEvidence.stream().map(CaseTable::snapshot).toList());
        m.put("conclusion", conclusion);
        m.put("displayConclusion", displayConclusion(""));
        m.put("guarantees", guarantees.stream().map(g -> Map.of("id", g.name(), "desc", g.desc())).toList());
        m.put("falsifier", falsifier);
        m.put("findingCodes", findingCodes);
        m.put("llmRole", llmRole);
        m.put("status", status());
        m.put("selfContained", selfContained());
        return m;
    }

    /** 便于按权威输入 + 准则 + 检查点逐步构造。 */
    public static Builder builder(String step, String phase, String name) {
        return new Builder(step, phase, name);
    }

    public static final class Builder {
        private final String step, phase, name;
        private String question, authority, method, conclusion, falsifier;
        private final List<String> inputs = new ArrayList<>();
        private final List<Checkpoint> checkpoints = new ArrayList<>();
        private final List<CaseTable> caseEvidence = new ArrayList<>();
        private final List<Guarantee> guarantees = new ArrayList<>();
        private final List<String> findingCodes = new ArrayList<>();

        private Builder(String step, String phase, String name) {
            this.step = step; this.phase = phase; this.name = name;
        }

        public Builder question(String v) { this.question = v; return this; }
        public Builder authority(String v) { this.authority = v; return this; }
        public Builder input(String v) { if (v != null && !v.isBlank()) inputs.add(v); return this; }
        public Builder method(String v) { this.method = v; return this; }
        public Builder check(String id, String criterion, String expected, String observed,
                             String outcome, List<Integer> lineNos, String evidence) {
            checkpoints.add(new Checkpoint(id, criterion, expected, observed, outcome, lineNos, evidence));
            return this;
        }
        public Builder evidence(String title, String note, List<String> columns, List<List<String>> rows) {
            caseEvidence.add(new CaseTable(title, note, columns, rows));
            return this;
        }
        public Builder evidence(CaseTable table) {
            if (table != null) caseEvidence.add(table);
            return this;
        }
        public Builder conclusion(String v) { this.conclusion = v; return this; }
        public Builder guarantee(Guarantee... gs) { this.guarantees.addAll(List.of(gs)); return this; }
        public Builder falsifier(String v) { this.falsifier = v; return this; }
        public Builder findingCode(String v) { if (v != null && !v.isBlank()) findingCodes.add(v); return this; }

        public RecognitionStep build() {
            return new RecognitionStep(step, phase, name, question, authority, inputs, method,
                    checkpoints, caseEvidence, conclusion, guarantees, falsifier, findingCodes);
        }
    }
}
