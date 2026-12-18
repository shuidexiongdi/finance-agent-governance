package com.bank.qc;

import com.bank.qc.pipeline.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 0：数据契约 / L1 规范化 / L2 案例绑定门禁。 */
class PipelineContractTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final CaseBundleLoader loader = new CaseBundleLoader(mapper);
    private final TranscriptNormalizer normalizer = new TranscriptNormalizer();
    private final CaseBindingGate gate = new CaseBindingGate();

    private static final String REAL_TRANSCRIPT = """
            前海智慧优选2026A养老年金保险分红型 — 客户回访语音文本
            （客户：尹爱华女士 ｜ 回访工号：691 ｜ 投保日期：2026年10月31日 ｜ 通话时长：约3分6秒）
            （来源：两张回访转写截图合并去重；两图在 1分23秒–1分35秒 处重叠，已按时间戳去重）

            坐席：（0分1秒）您好，请问您是尹爱华女士吗？
            客户：（0分5秒）嗯，是吧。
            坐席：（0分6秒）尹爱华女士您好，我是前海人寿保险公司的服务人员，工号691，感谢您于2026年的10月31日通过代理人购买了我公司的前海智慧优选2026A养老年金保险分红型，为了维护您的权益，给您电话回访，占用您2~3分钟时间，请问您方便吗？
            客户：（0分27秒）嗯，好。
            """;

    private static final String SAME_CASE = """
            前海盛世财富终身寿险（万能型） — 客户回访语音文本
            （客户：1680790客户女士 ｜ 回访工号：*** ｜ 投保日期：2015-04-15）

            坐席：（0分1秒）您好，请问您是1680790客户女士吗？
            客户：是。
            坐席：（0分6秒）您购买的前海盛世财富终身寿险（万能型），保险期间是终身，是一次性缴费的，缴费金额是20000.00元，请问您是否了解？
            客户：了解。
            """;

    @Test
    void caseBundleLoadsBothSourceTables() {
        CaseBundle b = loader.get();
        assertEquals("CASE-2015-1680790", b.caseId);
        assertEquals(13, b.standardQuestions.size(), "标准题目 13 题");
        assertTrue(b.policyData.size() >= 21, "客户与保单信息 + 险种信息");
        assertEquals(5, b.qualityConflicts.size(), "口径冲突登记");
        assertTrue(b.dataGaps.size() >= 9, "缺口必须显式登记");
        assertTrue(b.hasSystemValue("回执签收日"));
        assertFalse(b.hasSystemValue("投保人出生日期"), "字面（空）不算权威值");
        assertFalse(b.hasSystemValue("投保人证件号码"), "脱敏值进白名单，不作权威值");
        assertNotNull(b.fingerprint());
        assertEquals("您好，请问您是{{customerMarker}}吗？", b.question(1).template);
    }

    @Test
    void normalizerStripsTimestampsAndMetaAndKeepsLineNumbers() {
        NormalizedTranscript n = normalizer.normalize(REAL_TRANSCRIPT);
        assertEquals(9, n.getTotalLines());
        assertEquals(4, n.getTurns().size(), "仅显式角色行构成轮次");
        assertEquals(2, n.agentTurns().size());
        assertEquals(2, n.customerTurns().size());
        assertEquals("您好，请问您是尹爱华女士吗？", n.agentTurns().get(0).text(), "时间戳不应并入正文");
        assertEquals("（0分1秒）", n.agentTurns().get(0).timestamp());
        assertEquals(5, n.agentTurns().get(0).originalLineNo(), "证据行号回指原文");
        assertFalse(n.normalizedText().contains("0分1秒"));
        assertTrue(n.getMetaLines().stream().anyMatch(s -> s.contains("客户回访语音文本")));
        assertEquals("尹爱华女士", n.fact("customerMarker"));
        assertEquals("691", n.fact("agentNo"));
        assertEquals("2026年10月31日", n.fact("applicationDate"));
        assertEquals("前海智慧优选2026A养老年金保险分红型", n.fact("productName"));
    }

    @Test
    void realTranscriptIsRejectedByCaseBindingGate() {
        BindingResult r = gate.check(normalizer.normalize(REAL_TRANSCRIPT), loader.get());
        assertFalse(r.accepted());
        assertEquals(BindingResult.CASE_MISMATCH, r.decision());
        assertTrue(r.mismatches().size() >= 3, "客户标识/日期/产品应不一致: " + r.mismatches());
        assertTrue(r.manualConflicts().size() >= 5, "口径冲突转人工确认，不自动判违规");
        assertTrue(r.reason().contains("拒绝跨单比对"));
    }

    @Test
    void sameCasePassesAndMaskedValuesAreWhitelisted() {
        BindingResult r = gate.check(normalizer.normalize(SAME_CASE), loader.get());
        assertTrue(r.accepted(), r.reason() + " " + r.mismatches());
        assertEquals(BindingResult.ACCEPT, r.decision());
        assertTrue(r.matched().size() >= 3, "至少客户标识/日期/产品一致");
        assertTrue(r.whitelisted().stream().anyMatch(s -> s.startsWith("agentNo")), "脱敏工号不参与校验");
        assertFalse(r.whitelisted().isEmpty());
    }

    @Test
    void insufficientEvidenceIsFailClosed() {
        BindingResult r = gate.check(normalizer.normalize("坐席：您好。\n客户：嗯。"), loader.get());
        assertFalse(r.accepted());
        assertEquals(BindingResult.INSUFFICIENT_EVIDENCE, r.decision());
    }

    @Test
    void evidenceRequiresLineOrSystemValue() {
        VerdictEvidence noEvidence = new VerdictEvidence("R03", "SYSTEM_DATA", "L4b",
                "缺换证编码", java.util.List.of(), null, null, false, false, "数据缺失");
        VerdictEvidence withSystem = new VerdictEvidence("R25", "SYSTEM_DATA", "L4b",
                "回执签收日比对", java.util.List.of(), "2015-04-15", "2015-04-30", true, true, "日期不符");
        assertFalse(noEvidence.verifiable());
        assertTrue(withSystem.verifiable());
        Map<String, Object> snap = withSystem.snapshot();
        assertEquals("L4b", snap.get("layer"));
        assertEquals(true, snap.get("verifiable"));
    }

    @Test
    void realTranscriptFixtureIsAvailableForDrill() throws Exception {
        Path p = Path.of("src/test/resources/transcripts/real_callback.txt");
        assertTrue(Files.exists(p), "真实文本应作为阶段4灰度演练的固定样本");
        assertTrue(Files.readString(p).contains("尹爱华"));
    }
}
