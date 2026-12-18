package com.bank.qc.pipeline;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 把「当前这一单」的真实执行产物转成可审阅的表格。
 *
 * <p>这一步刻意只做只读投影，不新增判定：账本里出现「32 轮」时，必须能点开看到这 32 轮
 * 每一轮的角色、原文行、规范化正文；出现「4 个字段一致」时，必须能逐键看到系统期望与录音观测。</p>
 */
public final class CaseEvidenceRows {

    private CaseEvidenceRows() {}

    private static String clip(String s, int max) {
        if (s == null) return "";
        String v = s.replaceAll("\\s+", " ").trim();
        return v.length() <= max ? v : v.substring(0, max) + "…";
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static List<String> row(String... cells) { return List.of(cells); }

    /** 步1：逐句解析结果。 */
    public static RecognitionStep.CaseTable turns(NormalizedTranscript n, String[] originalLines) {
        List<List<String>> rows = new ArrayList<>();
        for (NormalizedTranscript.Turn t : n.getTurns()) {
            String original = t.originalLineNo() >= 1 && t.originalLineNo() <= originalLines.length
                    ? originalLines[t.originalLineNo() - 1] : "";
            rows.add(row(
                    "L" + t.originalLineNo(),
                    t.role() == NormalizedTranscript.Role.AGENT ? "坐席" : "客户",
                    t.timestamp() == null || t.timestamp().isBlank() ? "无" : t.timestamp(),
                    clip(original, 90),
                    clip(t.text(), 90),
                    factsOnLine(n, t.text())
            ));
        }
        return new RecognitionStep.CaseTable("逐句解析结果（当前用例 " + n.getTurns().size() + " 句）",
                "每行都能回指原文行号；「识别事实」列显示这句话贡献的绑定事实",
                List.of("原文行", "角色", "时间戳", "原文", "规范化正文", "识别事实"), rows);
    }

    private static String factsOnLine(NormalizedTranscript n, String text) {
        List<String> hits = new ArrayList<>();
        for (Map.Entry<String, String> e : n.getFacts().entrySet()) {
            String v = e.getValue();
            if (v != null && !v.isBlank() && text.contains(v)) {
                hits.add(VerificationReport.fieldLabel(e.getKey()) + "=" + v);
            }
        }
        return hits.isEmpty() ? "-" : String.join("；", hits);
    }

    /** 步1：抬头/元信息行。 */
    public static RecognitionStep.CaseTable metaLines(NormalizedTranscript n, String[] originalLines) {
        List<List<String>> rows = new ArrayList<>();
        // 元信息行由规范化器剥离；用原文行与事实反查，逐行注明是否参与事实抽取。
        Set<Integer> turnLines = n.getTurns().stream()
                .map(NormalizedTranscript.Turn::originalLineNo).collect(Collectors.toSet());
        for (int i = 1; i <= originalLines.length; i++) {
            String line = originalLines[i - 1];
            if (line == null || line.isBlank()) continue;
            if (turnLines.contains(i)) continue;
            rows.add(row("L" + i, clip(line, 110),
                    "抬头/元信息（已剥离，不进正文）", factHint(n, line)));
        }
        return new RecognitionStep.CaseTable("未计入对话的行（当前用例 " + rows.size() + " 行）",
                "这些行不会被当成坐席发言；括号抬头若含客户/工号/日期/产品，会进入事实抽取",
                List.of("原文行", "原文", "处理", "抽取提示"), rows);
    }

    private static String factHint(NormalizedTranscript n, String line) {
        List<String> hits = new ArrayList<>();
        for (Map.Entry<String, String> e : n.getFacts().entrySet()) {
            if (e.getValue() != null && line.contains(e.getValue())) {
                hits.add(VerificationReport.fieldLabel(e.getKey()) + "=" + e.getValue());
            }
        }
        return hits.isEmpty() ? "-" : String.join("；", hits);
    }

    /** 步1：抽取事实表。 */
    public static RecognitionStep.CaseTable facts(NormalizedTranscript n) {
        List<List<String>> rows = new ArrayList<>();
        for (Map.Entry<String, String> e : n.getFacts().entrySet()) {
            rows.add(row(VerificationReport.fieldLabel(e.getKey()), e.getValue(), e.getKey()));
        }
        return new RecognitionStep.CaseTable("从录音抽取的事实（当前用例 " + rows.size() + " 项）",
                "这些值随后只与本单保单/客户信息比对；查不到出处的会登记为缺陷",
                List.of("字段", "录音观测值", "内部键"), rows);
    }

    /** 步2：客户应答分类逐条。 */
    public static RecognitionStep.CaseTable classifications(Diagnostics d,
                                                             List<Integer> mismatchLines) {
        List<List<String>> rows = new ArrayList<>();
        for (Map<String, Object> c : d.getClassifications()) {
            int line = c.get("lineNo") instanceof Integer i ? i : -1;
            rows.add(row(
                    "L" + line,
                    clip(str(c.get("text")), 70),
                    str(c.get("primary")),
                    str(c.get("combined")),
                    str(c.get("handling")),
                    clip(str(c.get("evidence")), 40),
                    mismatchLines.contains(line) ? "不一致（见缺陷）" : "一致"
            ));
        }
        return new RecognitionStep.CaseTable("应答分类逐条（当前用例 " + rows.size() + " 条）",
                "引擎当场给出的分类与独立复算结果逐条对照；「一致」表示复算命中同一类",
                List.of("原文行", "客户原话", "主类", "组合类", "处理", "命中词", "复算"), rows);
    }

    /** 步2：规则锚点命中位置。 */
    public static RecognitionStep.CaseTable anchors(Diagnostics d) {
        List<List<String>> rows = new ArrayList<>();
        for (Map<String, Object> a : d.getAnchorHits()) {
            rows.add(row(str(a.get("ruleId")), str(a.get("anchor")),
                    "L" + str(a.get("lineNo")), str(a.get("role")), clip(str(a.get("text")), 70)));
        }
        return new RecognitionStep.CaseTable("规则锚点命中（当前用例 " + rows.size() + " 处）",
                "只显示命中位置，不代表违规；用于排查「话题词被当成证据词」",
                List.of("规则", "锚点词", "原文行", "角色", "句子"), rows);
    }

    /**
     * 步3：旧引擎清洗对照的未分类应答逐条明细。
     *
     * <p>账本里「未清洗 15 条 → 清洗后 3 条」必须能点开看到具体是哪几条、
     * 每行原话是什么、清洗后是否仍然未分类，而不是只给两个数字。</p>
     */
    public static List<RecognitionStep.CaseTable> cleaningUnclassified(Map<String, Object> cmp) {
        List<String> rawAll = strList(cmp.get("rawCategoriesAll"));
        List<String> cleanedAll = strList(cmp.get("cleanedCategoriesAll"));

        // 清洗前/后是同一批客户应答，按「应答序号」一一对应（清洗会重建文本、行号会重排，
        // 因此不能用行号匹配；原始行号只从清洗前的条目取，用于回指原文）。
        List<List<String>> rawRows = new ArrayList<>();     // 未清洗时 UNKNOWN 的每一条
        List<List<String>> cleanedRows = new ArrayList<>(); // 清洗后仍 UNKNOWN 的每一条
        List<List<String>> fixedRows = new ArrayList<>();   // 清洗后转为可分类的每一条
        int n = Math.min(rawAll.size(), cleanedAll.size());
        for (int i = 0; i < n; i++) {
            String raw = rawAll.get(i);
            String cleaned = cleanedAll.get(i);
            boolean rawU = raw != null && raw.contains("UNKNOWN");
            boolean cleanedU = cleaned != null && cleaned.contains("UNKNOWN");
            if (!rawU) continue;                       // 本对照只解释「未清洗的 UNKNOWN 后来怎样了」
            String origLine = "L" + lineNoOf(raw);     // 原始行号（回指原文用）
            String origText = utterance(raw);          // 清洗前原话（带时间戳等元信息）
            String cleanText = utterance(cleaned);     // 清洗后原话
            String cleanCat = categoryLabel(cleaned);  // 清洗后分类
            rawRows.add(row(origLine, clip(categoryLabel(raw), 42), clip(origText, 70),
                    cleanedU ? "清洗后仍未分类" : "清洗后已可分类"));
            if (cleanedU) {
                cleanedRows.add(row(origLine, clip(cleanCat, 42), clip(cleanText, 70)));
            } else {
                fixedRows.add(row(origLine, clip(cleanCat, 42), clip(cleanText, 70)));
            }
        }

        RecognitionStep.CaseTable t1 = new RecognitionStep.CaseTable(
                "未清洗时未分类应答逐条（当前用例 " + rawRows.size() + " 条）",
                "旧引擎直接读原始转写（含时间戳等元信息）时判为 UNKNOWN 的应答；按应答序号与清洗后逐条对齐，「清洗后」列显示剥离元信息后的变化，原文行可回指",
                List.of("原文行", "分类判定", "客户原话（未清洗）", "清洗后"), rawRows);

        RecognitionStep.CaseTable t2 = new RecognitionStep.CaseTable(
                "清洗后仍未分类应答逐条（当前用例 " + cleanedRows.size() + " 条）",
                "剥离时间戳/元信息后仍未被应答词库覆盖的应答（原文行是清洗前的行号）；这些是词库缺口候选，需人工补词，不由模型猜测",
                List.of("原文行", "清洗后分类", "客户原话（清洗后）"), cleanedRows);

        RecognitionStep.CaseTable t3 = new RecognitionStep.CaseTable(
                "清洗后由未知转为可分类（当前用例 " + fixedRows.size() + " 条）",
                "这些应答在原始转写下被时间戳/元信息干扰而误判为 UNKNOWN，剥离后命中词库；证明判定曾依赖输入噪声",
                List.of("原文行", "清洗后分类", "客户原话（清洗后）"), fixedRows);

        return List.of(t1, t2, t3);
    }

    private static List<String> strList(Object o) {
        if (o == null) return List.of();
        if (o instanceof List<?> l) {
            List<String> out = new ArrayList<>();
            for (Object x : l) out.add(str(x));
            return out;
        }
        return List.of();
    }

    /** responseCategories 条目格式：L{行号} {分类}/{typeLabel}[(组合)]：{文本} */
    private static String lineNoOf(String s) {
        String v = str(s);
        if (!v.startsWith("L")) return "";
        int sp = v.indexOf(' ');
        return sp > 1 ? v.substring(1, sp) : "";
    }

    private static String categoryLabel(String s) {
        String v = str(s);
        int colon = v.indexOf('：');
        String head = colon > 0 ? v.substring(0, colon) : v;
        int sp = head.indexOf(' ');
        return sp >= 0 ? head.substring(sp + 1).trim() : head;
    }

    private static String utterance(String s) {
        String v = str(s);
        int colon = v.indexOf('：');
        return colon > 0 && colon < v.length() - 1 ? v.substring(colon + 1) : "";
    }

    /** 步3：控制变量主表的逐项结果（由探针在 applyMutations 时补入）。 */
    public static RecognitionStep.CaseTable mutations(List<ControlVariableLab.Outcome> outcomes,
                                                       java.util.function.Function<ControlVariableLab.Outcome, String> format) {
        List<List<String>> rows = new ArrayList<>();
        for (ControlVariableLab.Outcome o : outcomes) {
            rows.add(row(o.id(), o.name(), clip(o.expectation(), 60),
                    format.apply(o), o.asExpected() ? "符合预期" : "不符合预期（已登记缺陷）",
                    clip(o.note(), 60), o.attribution()));
        }
        return new RecognitionStep.CaseTable("单条件实验逐项（当前用例 " + rows.size() + " 项）",
                "每行只改一个输入条件；「实测」列给出实验前后的完整指标",
                List.of("算子", "改了什么", "预期", "实测（前→后）", "结论", "说明", "归因层"), rows);
    }

    /** 步4：逐句对齐（兼容旧调用，不带登记去向）。 */
    public static RecognitionStep.CaseTable alignments(List<QuestionAligner.Alignment> alignments) {
        return alignments(alignments, List.of());
    }

    /**
     * 步4：逐句对齐。
     *
     * <p>展示层改进：未对齐的句子不再只写「不采用」让人以为被丢弃，而是给出「登记去向」——
     * 这句实际被登记为哪道题的再确认动作、或哪个差异题/追问单元，点题号可跳到题目级判定单元。
     * 这里只做只读投影，去向完全来自 QuestionUnit 的真实登记，不新增判定。</p>
     */
    public static RecognitionStep.CaseTable alignments(List<QuestionAligner.Alignment> alignments,
                                                       List<QuestionUnit> units) {
        List<List<String>> rows = new ArrayList<>();
        for (QuestionAligner.Alignment a : alignments) {
            String adopted = a.accepted()
                    ? "采用" : (a.intentAligned() ? "采用·动作意图对齐" : "未匹配标准题·已登记为追问/差异题");
            String where = a.accepted()
                    ? "第" + a.questionNo() + "题·" + clip(a.questionName(), 16) + "（已对齐）"
                    : (a.intentAligned()
                        ? "第" + a.intentQuestionNo() + "题·" + clip(a.intentName(), 16) + "（再确认动作）"
                        : registrationOf(a.lineNo(), units));
            int qNo = a.displayQuestionNo();
            String qName = a.intentAligned() && !a.accepted()
                    ? clip(a.intentName(), 12) + "·再确认动作" : a.questionName();
            rows.add(row("L" + a.lineNo(), clip(a.text(), 75),
                    qNo > 0 ? "第" + qNo + "题" : "未对齐",
                    qName, String.format(Locale.ROOT, "%.2f", a.score()),
                    adopted, where));
        }
        return new RecognitionStep.CaseTable("坐席话逐句对齐（当前用例 " + rows.size() + " 句）",
                "阈值 0.35；字面未对齐但命中动作词（如没听清/再确认）的坐席句，归入前后最近主单元作为再确认动作，标「采用·动作意图对齐」；点「登记去向」可跳转",
                List.of("原文行", "坐席话", "命中题", "题名", "相似度", "是否采用", "登记去向"), rows);
    }

    /** 反查某坐席行在本单 QuestionUnit 中登记到了哪里（只读投影）。 */
    private static String registrationOf(int lineNo, List<QuestionUnit> units) {
        if (units == null || units.isEmpty()) return "已登记为追问/差异题（未带单元明细）";
        for (QuestionUnit u : units) {
            if (u.getNo() <= 0 || u.getActions() == null) continue;
            for (QuestionUnit.Action ac : u.getActions()) {
                if (ac.lineNo() == lineNo && "RECONFIRM".equals(ac.type())) {
                    return "第" + u.getNo() + "题·" + clip(u.getName(), 16) + "（再确认动作）";
                }
            }
        }
        for (QuestionUnit u : units) {
            if (u.isDifferenceQuestion() && u.getAgentLineNo() == lineNo) {
                return "第" + u.getNo() + "题·差异题单元（追问/结束语）";
            }
        }
        return "待人工确认（未并入任何题）";
    }

    /** 步4：题目级判定单元。 */
    public static RecognitionStep.CaseTable units(List<QuestionUnit> units) {
        List<List<String>> rows = new ArrayList<>();
        for (QuestionUnit u : units) {
            StringBuilder resp = new StringBuilder();
            for (QuestionUnit.Response r : u.getResponses()) {
                if (resp.length() > 0) resp.append("；");
                resp.append("L").append(r.lineNo()).append("「").append(clip(r.text(), 28))
                        .append("」→").append(r.category());
            }
            StringBuilder act = new StringBuilder();
            for (QuestionUnit.Action a : u.getActions()) {
                if (act.length() > 0) act.append("；");
                act.append("L").append(a.lineNo()).append(" ").append(a.type())
                        .append("「").append(clip(a.text(), 26)).append("」");
            }
            rows.add(row(
                    "第" + u.getNo() + "题", u.getName(),
                    u.getAgentLineNo() > 0 ? "L" + u.getAgentLineNo() : "无",
                    u.isDifferenceQuestion() ? "差异题" : (u.aligned() ? "已对齐" : "未对齐"),
                    String.format(Locale.ROOT, "%.2f", u.getAlignmentScore()),
                    resp.length() == 0 ? "-" : clip(resp.toString(), 110),
                    act.length() == 0 ? "-" : clip(act.toString(), 90),
                    u.getChecked() == null || u.getChecked().isBlank() ? "未提供" : u.getChecked(),
                    u.getEvidenceLines().toString()
            ));
        }
        return new RecognitionStep.CaseTable("题目级判定单元（当前用例 " + rows.size() + " 题）",
                "每题都列出实际听到的客户应答、解释/再确认动作与证据行号；勾选结果缺失不代表答错",
                List.of("题号", "题名", "坐席行", "对齐", "得分", "客户应答（逐条）", "解释/再确认", "勾选结果", "证据行"), rows);
    }

    /** 步5：规则责任矩阵落到本单所需数据。 */
    public static RecognitionStep.CaseTable rules(RuleJudgeMetadata metadata, CaseBundle b) {
        List<List<String>> rows = new ArrayList<>();
        for (RuleJudgeMetadata.Entry e : metadata.all()) {
            List<String> missing = new ArrayList<>();
            List<String> present = new ArrayList<>();
            for (String need : e.requiredData) {
                String v = b.systemValue(need);
                if (b.hasSystemValue(need) || b.dataGaps.stream().anyMatch(g -> g.contains(need))) present.add(need);
                else missing.add(need);
            }
            rows.add(row(e.id, e.layer, e.judgeMode,
                    e.requiredData.isEmpty() ? "无" : String.join("、", e.requiredData),
                    missing.isEmpty() ? "本单具备或已登记缺口" : "本单缺：" + String.join("、", missing),
                    e.llmAllowed ? "允许（限语义层）" : "禁止",
                    clip(e.reason, 60)));
        }
        return new RecognitionStep.CaseTable("规则判定责任（当前用例 " + rows.size() + " 条规则）",
                "逐条显示每条规则需要什么权威数据、本单是否具备、是否允许 LLM 参与",
                List.of("规则ID", "判定层", "判定方式", "所需数据", "本单数据状态", "LLM", "依据"), rows);
    }

    /** 步5：缺口与勾选缺失。 */
    public static RecognitionStep.CaseTable gaps(CaseBundle b) {
        List<List<String>> rows = new ArrayList<>();
        for (String g : b.dataGaps) {
            rows.add(row("系统字段缺口", g, "显式登记转人工，不由模型补全"));
        }
        for (CaseBundle.StandardQuestion q : b.standardQuestions) {
            String ck = q.checked;
            if (ck == null || ck.isBlank() || ck.startsWith("未知")) {
                rows.add(row("问卷勾选缺失", "第" + q.no + "题 " + q.name,
                        "勾选类规则转人工；截图勾选状态不足以作权威判定"));
            }
        }
        return new RecognitionStep.CaseTable("缺口逐项登记（当前用例 " + rows.size() + " 项）",
                "缺口来自系统侧未给值，逐项登记；不会把「不知道」当成「通过」",
                List.of("类型", "字段/题目", "处理"), rows);
    }

    /** 步6：绑定键逐键对照。 */
    public static RecognitionStep.CaseTable binding(CaseBundle b, BindingResult binding,
                                                    NormalizedTranscript n) {
        List<List<String>> rows = new ArrayList<>();
        for (Map.Entry<String, String> e : b.bindingKeys.entrySet()) {
            String key = e.getKey();
            String expected = e.getValue();
            String observed = n.getFacts().get(key);
            String verdict;
            if (expected == null || expected.isBlank()) verdict = "系统侧无值（不参与比对）";
            else if (b.maskWhitelist.stream().anyMatch(expected::contains)) verdict = "脱敏白名单（不参与比对）";
            else if (binding.mismatches().stream().anyMatch(m -> m.startsWith(key + ":"))) verdict = "不一致（拒绝判定）";
            else if (binding.matched().stream().anyMatch(m -> m.startsWith(key + "="))) verdict = "一致";
            else if (binding.unobservable().contains(key)) verdict = "录音未提及（不当作一致）";
            else verdict = "未比对";
            rows.add(row(VerificationReport.fieldLabel(key),
                    expected == null || expected.isBlank() ? "（空）" : expected,
                    observed == null || observed.isBlank() ? "录音未提及" : observed,
                    verdict,
                    binding.whitelisted().stream().anyMatch(w -> w.startsWith(key + "=")) ? "是" : "否"));
        }
        return new RecognitionStep.CaseTable("绑定键逐键对照（当前用例 " + rows.size() + " 个字段）",
                "期望只来自本单保单/客户信息；脱敏值与系统缺值都不参与比对，也不冒充一致",
                List.of("字段", "系统期望", "录音观测", "判定", "脱敏白名单"), rows);
    }

    /** 步6：口径冲突逐条。 */
    public static RecognitionStep.CaseTable conflicts(BindingResult binding) {
        List<List<String>> rows = new ArrayList<>();
        for (String c : binding.manualConflicts()) {
            rows.add(row(clip(c, 160), "人工确认（MANUAL_CONFIRM）", "不自动判违规"));
        }
        return new RecognitionStep.CaseTable("口径冲突（当前用例 " + rows.size() + " 条）",
                "系统值与话术或录音写法不同但业务上可解释时，登记人工确认，不擅自判错",
                List.of("冲突内容", "处理", "是否判违规"), rows);
    }
}
