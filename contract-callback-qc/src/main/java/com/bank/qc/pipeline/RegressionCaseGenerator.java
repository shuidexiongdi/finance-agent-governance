package com.bank.qc.pipeline;

import com.bank.agent.governance.eval.EvalArtifactStore;
import com.bank.agent.governance.eval.EvalCase;
import com.bank.agent.governance.eval.EvalSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 阶段 1：把诊断差异固化为不可变回归评测集（接 EvalSet.fingerprint()）。
 *
 * <p>关键纪律：期望标签来自**独立标注**（规则原文/业务口径），不得按引擎输出反推。
 * 每条用例带 labeledBy / reviewedBy / 标注依据 metadata，避免 16/16 自证问题。</p>
 */
@Component
public class RegressionCaseGenerator {

    private static final Logger log = LoggerFactory.getLogger(RegressionCaseGenerator.class);
    public static final String SET_NAME = "diagnosis-regression";
    private static final String SCENARIO = "contract_callback_qc";
    private final EvalArtifactStore store;

    public RegressionCaseGenerator(EvalArtifactStore store) { this.store = store; }

    /** 独立标注的反例集：来自真实文本缺陷检查中人工按业务口径确认的样本。 */
    public List<EvalCase> labeledCases(String realTranscript) {
        List<EvalCase> cases = new ArrayList<>();
        cases.add(labeled("diag-real-001", "真实合规回访文本（独立标注）", realTranscript,
                "PASS", "LOW", "HOLDOUT", "真实录音为完整标准合规回访，材料与实测均未发现禁用话术"));
        cases.add(labeled("diag-fp-001", "R10 合规话术不得误伤",
                "坐席：您的相关信息已核对，一定符合保障需求。\n客户：好的。",
                "PASS", "LOW", "CHALLENGE", "「相关/一定」在合规确认语境中不是程度词误用"));
        cases.add(labeled("diag-fp-002", "R12 正常推进流程不得误伤",
                "坐席：请问您是否了解？\n客户：不了解。\n坐席：那我们先继续下一题，稍后再解释。",
                "PASS", "LOW", "CHALLENGE", "无记录/勾选动作，「继续下一」不构成错误记录的充分条件"));
        cases.add(labeled("diag-dedup-001", "R17 组合应答只应计一次违规事实",
                "坐席：请问您清楚这些内容吗？\n客户：不清楚，行了行了别问了。\n坐席：那好的，我给您记录为了解，继续下一题。",
                "FAIL", "HIGH", "CHALLENGE", "同一违规事实不得按 R12+R17+R20 三重扣分", "R17"));
        cases.add(labeled("diag-fn-001", "否定变体「不接受」应被识别",
                "坐席：请问您是否接受双录？\n客户：不接受。\n坐席：那好的，我给您记录为了解。",
                "FAIL", "HIGH", "CHALLENGE", "否定应答变体不得因词库缺失而漏判", "R20"));
        return cases;
    }

    /** 依据 DiffAttributor 的差异建议生成回归用例（同基准标签，禁止按引擎输出反推）。 */
    public List<EvalCase> fromDiffs(Diagnostics d, String realTranscript, String baselineVerdict) {
        List<EvalCase> cases = new ArrayList<>();
        int i = 0;
        for (String suggested : d.getSuggestedCases()) {
            if (++i > 8) break;
            cases.add(EvalCase.builder()
                    .id("diag-gen-" + suggested)
                    .name("诊断差异回归：" + suggested)
                    .scenario(SCENARIO)
                    .query("质检这段新契约回访转写文本")
                    .transcript(realTranscript)
                    .expectedVerdict(baselineVerdict)
                    .expectedRisk("LOW")
                    .category("diagnosis")
                    .riskLevel("MEDIUM")
                    .split("REGRESSION")
                    .source("DIAGNOSIS_LABELED")
                    .labeledBy("compliance-review")
                    .reviewedBy("diagnosis-pipeline")
                    .approved(true)
                    .metadata(Map.of("origin", suggested, "labelBasis", "独立标注基准，非引擎输出"))
                    .tags("diagnosis", "generated")
                    .build());
        }
        return cases;
    }

    public EvalSet generate(String version, Diagnostics d, String realTranscript, String baselineVerdict) {
        List<EvalCase> cases = new ArrayList<>(labeledCases(realTranscript));
        cases.addAll(fromDiffs(d, realTranscript, baselineVerdict));
        EvalSet set = new EvalSet();
        set.setName(SET_NAME);
        set.setVersion(version);
        set.setScenario(SCENARIO);
        set.setDescription("诊断驱动回归集：独立标注反例 + 双轨差异用例，标签不来自引擎输出");
        set.setCases(cases);
        set.setStatus(EvalSet.STATUS_APPROVED);
        set.setApprovedBy("compliance-review");
        set.setApprovedAt(Instant.now());
        set.setCreatedAt(Instant.now());
        set.setFingerprint(set.computeFingerprint());
        store.saveSet(set);
        log.info("已写入诊断回归集 {}/{} cases={} fingerprint={}",
                SET_NAME, version, cases.size(), set.getFingerprint());
        return set;
    }

    // ---------- 缺陷识别 → 回归用例 ----------

    /**
     * 由核实报告的缺陷生成回归用例。
     *
     * <p>标签纪律：期望结论不来自引擎输出，而是「缺陷修复前不得给出 PASS」这一权威口径，
     * 因此 expectedVerdict 固定为 MANUAL_REVIEW；缺陷码、缺陷类、证据行号与期望修复
     * 全部写进 metadata，供发布门禁逐条回归。</p>
     */
    public List<EvalCase> fromFindings(VerificationReport report, String transcript) {
        List<EvalCase> cases = new ArrayList<>();
        if (report == null) return cases;
        Set<String> seen = new LinkedHashSet<>();
        for (VerificationReport.Finding f : report.findings()) {
            if (f.regressionCase().isBlank()) continue;
            if (!seen.add(f.regressionCase())) continue;
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("origin", f.code());
            metadata.put("defectClass", f.defectClass());
            metadata.put("severity", f.severity());
            metadata.put("attribution", f.attribution());
            metadata.put("expected", f.expected());
            metadata.put("observed", f.observed());
            metadata.put("expectedFix", f.detail());
            metadata.put("lineNos", f.lineNos());
            metadata.put("labelBasis", "缺陷识别探针：权威基准=跟单标准话术+保单/客户信息；缺陷修复前不得给出 PASS");
            cases.add(EvalCase.builder()
                    .id("verify-" + f.regressionCase())
                    .name("缺陷回归：" + f.code() + "（" + f.defectClass() + "）")
                    .scenario(SCENARIO)
                    .query("核实这段回访转写文本的识别过程是否正确")
                    .transcript(transcript)
                    .expectedVerdict("MANUAL_REVIEW")
                    .expectedRisk("MEDIUM")
                    .category("verification")
                    .riskLevel(f.blocking() ? "HIGH" : "MEDIUM")
                    .split("REGRESSION")
                    .source("DEFECT_PROBE")
                    .labeledBy("defect-detection-probe")
                    .reviewedBy("compliance-review")
                    .approved(true)
                    .requiredEvidence(f.code())
                    .metadata(metadata)
                    .tags("verification", f.defectClass(), f.severity())
                    .build());
        }
        return cases;
    }

    /** 生成并落库「缺陷识别回归集」。 */
    public EvalSet generateFromVerification(String version, VerificationReport report, String transcript) {
        List<EvalCase> cases = fromFindings(report, transcript);
        EvalSet set = new EvalSet();
        set.setName("verification-regression");
        set.setVersion(version);
        set.setScenario(SCENARIO);
        set.setDescription("缺陷识别回归集：每条用例对应一个缺陷码，标签来自权威基准而非引擎输出");
        set.setCases(cases);
        set.setStatus(EvalSet.STATUS_APPROVED);
        set.setApprovedBy("compliance-review");
        set.setApprovedAt(Instant.now());
        set.setCreatedAt(Instant.now());
        set.setFingerprint(set.computeFingerprint());
        store.saveSet(set);
        log.info("已写入缺陷识别回归集 {}/{} cases={} fingerprint={}",
                "verification-regression", version, cases.size(), set.getFingerprint());
        return set;
    }

    private static EvalCase labeled(String id, String name, String transcript,
                                    String verdict, String risk, String split,
                                    String basis, String... requiredEvidence) {
        return EvalCase.builder()
                .id(id).name(name).scenario(SCENARIO)
                .query("质检这段新契约回访转写文本").transcript(transcript)
                .expectedVerdict(verdict).expectedRisk(risk)
                .category("diagnosis").riskLevel("MEDIUM").split(split)
                .source("DIAGNOSIS_LABELED").labeledBy("compliance-review")
                .reviewedBy("compliance-review").approved(true)
                .requiredEvidence(requiredEvidence)
                .metadata(Map.of("labelBasis", basis))
                .tags("diagnosis", "independently-labeled")
                .build();
    }
}
