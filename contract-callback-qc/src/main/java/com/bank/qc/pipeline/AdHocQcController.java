package com.bank.qc.pipeline;

import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.skill.SkillRegistry;
import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.agent.governance.skill.SkillVersion;
import com.bank.qc.engine.QcRuleEngine;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 自建案例质检接口（快速验证 / 评测 / 诊断）。
 *
 * <p>调用方随转写文本一起送入该单的保单/客户信息与标准话术，系统按同一套 L1→L5 管线判定，
 * 返回标准化结果（qc-result/1.0）。与主接口 {@code POST /api/qc/inspect} 的区别：
 * 本接口不经过治理管线（无 HITL 挂起、无审计落库），仅用于验证与评测；
 * 正式质检请走主接口并携带 caseData。</p>
 */
@RestController
@RequestMapping("/api/qc/adhoc")
public class AdHocQcController {

    private static final String SKILL = "qc.contract_review";

    private final QcPipeline pipeline;
    private final SkillRegistry skillRegistry;
    private final AdHocCaseBundleFactory factory;
    private final StandardQcResultAssembler assembler;
    private final AdHocPresetService presets;

    public AdHocQcController(QcPipeline pipeline, SkillRegistry skillRegistry,
                             AdHocCaseBundleFactory factory, StandardQcResultAssembler assembler,
                             AdHocPresetService presets) {
        this.pipeline = pipeline;
        this.skillRegistry = skillRegistry;
        this.factory = factory;
        this.assembler = assembler;
        this.presets = presets;
    }

    public record AdHocInspectRequest(String transcript, String mode, String bindingPolicy,
                                      AdHocCaseInput caseData) {}

    @PostMapping("/inspect")
    public ResponseEntity<Map<String, Object>> inspect(@RequestBody AdHocInspectRequest req) {
        if (req == null || req.transcript() == null || req.transcript().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "transcript 不能为空"));
        }
        try {
            AdHocCaseBundleFactory.AdHocBundle adhoc = factory.build(req.caseData());
            QcPipeline.PipelineOutcome outcome = pipeline.run(
                    req.transcript(), activeSpec(), null, null,
                    QcPipeline.RunOptions.withBundle(adhoc.bundle(), req.mode(), req.bindingPolicy()));
            Map<String, Object> body = new LinkedHashMap<>(
                    assembler.assemble(outcome, adhoc.bundle(), adhoc.warnings()));
            body.put("usage", "QUICK_VERIFICATION：未经过治理管线（无 HITL/审计），不得作为正式合规结论");
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    /** 只解析不判定：返回派生出的案例包摘要与解析告警，供页面/外部系统预览。 */
    @PostMapping("/normalize")
    public ResponseEntity<Map<String, Object>> normalize(@RequestBody AdHocCaseInput caseData) {
        try {
            AdHocCaseBundleFactory.AdHocBundle adhoc = factory.build(caseData);
            CaseBundle b = adhoc.bundle();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("caseId", b.caseId);
            out.put("version", b.version);
            out.put("fingerprint", b.fingerprint());
            out.put("policyFields", b.policyData);
            out.put("bindingKeys", b.bindingKeys);
            out.put("templateValues", b.templateValues);
            out.put("maskWhitelist", b.maskWhitelist);
            out.put("dataGaps", b.dataGaps);
            out.put("qualityConflicts", b.qualityConflicts.stream()
                    .map(c -> Map.<String, Object>of("id", String.valueOf(c.id),
                            "resolution", String.valueOf(c.resolution), "note", String.valueOf(c.note)))
                    .toList());
            out.put("questions", b.standardQuestions.stream()
                    .map(q -> Map.<String, Object>of("no", q.no, "name", String.valueOf(q.name),
                            "script", String.valueOf(q.verbatim), "checked", String.valueOf(q.checked)))
                    .toList());
            out.put("warnings", adhoc.warnings());
            return ResponseEntity.ok(out);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    /** 示例入参：外部系统可直接照此组装请求体。 */
    @GetMapping("/example")
    public Map<String, Object> example() {
        Map<String, Object> caseData = new LinkedHashMap<>();
        caseData.put("caseId", "ADHOC-DEMO-001");
        caseData.put("version", "adhoc-1");
        caseData.put("policyText", String.join("\n",
                "客户标识：尹爱华女士",
                "投保日期：2026年10月31日",
                "险种名称：前海智慧优选2026A养老年金保险分红型",
                "回访工号：691",
                "销售人员姓名：黄新武",
                "客服热线：956099",
                "保障期间（主险）：终身",
                "缴费频率：年交",
                "首期总保费：20000.00元",
                "回执签收日：2026-11-05"));
        caseData.put("scriptText", String.join("\n",
                "1｜确认本人｜您好，请问您是尹爱华女士吗？",
                "2｜确认投保信息｜尹爱华女士您好，我是前海人寿保险公司的服务人员，工号691，感谢您于2026年的10月31日通过代理人购买了我公司的前海智慧优选2026A养老年金保险分红型。",
                "3｜身份核对｜为确保是客户本人接受回访，我们需要核对您的身份信息，请问您的出生年月日是一九多少年几月几号？",
                "4｜保障需求｜请问这份保险产品是不是符合您的保障需求？",
                "5｜资料阅读｜请问您买保险的时候，对产品说明书和投保提示内容是否阅读并且知道吗？",
                "6｜本人签名｜请问投保单、投保提示书等资料上，需要投保人和被保险人亲自签名的地方和确认的事项，是不是由您本人亲笔签名和确认的？",
                "7｜风险提示语抄录｜请问投保单上的风险提示语是不是由您亲笔抄录的？",
                "8｜缴费与保险期间｜请问交费频率、交费金额、交费期间、保障期间您知道吗？",
                "9｜保险责任与免责｜请问这份产品的保险责任和责任免除，也就是保什么不保什么，您知道吗？",
                "10｜犹豫期与退保损失｜请问有逾期的提醒时间、期间以及享有的权利，由于期后退保可能产生的损失，您知道吗？",
                "11｜分红不确定性｜请问您购买的前海智慧优选2026A养老年金保险分红型是分红型的保险产品，宣传材料上的利益演示是基于公司精算及其他假设，保单的红利分配是不确定的，您知道吗？",
                "12｜销售人员确认｜为了更好的监督销售过程，请问您是通过销售人员黄新武购买的吗？",
                "13｜销售行为｜请问销售人员有没有向您推荐过非保险类的金融理财产品，有没有提前收取您的续期保费，或者向您承诺提前交纳保费，可享受优惠折扣呢？"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("transcript", "坐席：（0分1秒）您好，请问您是尹爱华女士吗？\n客户：（0分5秒）嗯，是吧。\n");
        body.put("mode", "STRICT");
        body.put("bindingPolicy", "ENFORCE");
        body.put("caseData", caseData);
        return body;
    }

    private SkillRuleSpec activeSpec() {
        AgentContext ctx = AgentContextHolder.get();
        String tenant = ctx == null ? null : ctx.tenantId();
        return skillRegistry.resolve(SKILL, tenant).map(SkillVersion::spec)
                .orElseGet(QcRuleEngine::defaultSpec);
    }

    /** 原始案例预设列表：页面「载入原始案例」下拉框的数据源。 */
    @GetMapping("/presets")
    public Map<String, Object> presetList() {
        return Map.of("presets", presets.list());
    }

    /** 单个预设全文：transcript + caseData，均为结构化 JSON。 */
    @GetMapping("/presets/{id}")
    public ResponseEntity<Map<String, Object>> preset(@PathVariable String id) {
        try {
            return ResponseEntity.ok(presets.get(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    /** 供页面与外部系统查看可用绑定策略。 */
    @GetMapping("/policies")
    public Map<String, Object> policies() {
        return Map.of("policies", List.of(
                Map.of("value", QcPipeline.RunOptions.POLICY_ENFORCE,
                        "desc", "默认：绑定不通过即拒绝判定（STRICT）或降级为红线诊断（DIAGNOSTIC）"),
                Map.of("value", QcPipeline.RunOptions.POLICY_LENIENT,
                        "desc", "绑定不通过仍做全层判定，但禁止给出 PASS"),
                Map.of("value", QcPipeline.RunOptions.POLICY_SKIP,
                        "desc", "调用方断言同案例，不做机器校验；结果标记为非合规结论")));
    }
}
