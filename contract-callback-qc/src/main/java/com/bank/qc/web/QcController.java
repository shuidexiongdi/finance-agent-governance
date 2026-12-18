package com.bank.qc.web;

import com.bank.qc.model.QcResult;
import com.bank.qc.pipeline.AdHocCaseBundleFactory;
import com.bank.qc.pipeline.AdHocCaseInput;
import com.bank.qc.pipeline.CaseBundle;
import com.bank.qc.service.QcService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** 契约回访质检 REST 接口。 */
@RestController
@RequestMapping("/api/qc")
public class QcController {

    private final QcService qcService;
    private final AdHocCaseBundleFactory adhocFactory;
    private final com.bank.qc.pipeline.CaseBundleRegistry caseRegistry;

    public QcController(QcService qcService, AdHocCaseBundleFactory adhocFactory,
                        com.bank.qc.pipeline.CaseBundleRegistry caseRegistry) {
        this.qcService = qcService;
        this.adhocFactory = adhocFactory;
        this.caseRegistry = caseRegistry;
    }

    /**
     * 质检请求体：
     * {"transcript":"坐席：... \n客户：...", "sessionId":"s-001",
     *  "mode":"STRICT|DIAGNOSTIC", "caseId":"CASE-...",
     *  "bindingPolicy":"ENFORCE|LENIENT|SKIP",
     *  "caseData":{"policyText":"...","scriptText":"..."}}
     *
     * <p>caseData 为可选：随转写文本一起送入该单保单/客户信息与标准话术，
     * 用于外部系统送审或快速验证；提供时优先于 caseId。</p>
     */
    public record InspectRequest(String transcript, String sessionId, String mode, String caseId,
                                 String bindingPolicy, AdHocCaseInput caseData) {}

    public record InspectResponse(String verdict, String riskLevel, String summary,
                                  QcResult result, String approvalId, String approvalHint,
                                  String engineMode, Map<String, Object> pipeline,
                                  Map<String, Object> standard, List<String> warnings) {}

    @PostMapping("/inspect")
    public ResponseEntity<InspectResponse> inspect(@RequestBody InspectRequest request) {
        if (request.transcript() == null || request.transcript().isBlank()) {
            return ResponseEntity.badRequest().body(new InspectResponse(
                    "REJECTED", "LOW", "transcript 不能为空", null, null, null, "N/A",
                    Map.of(), Map.of(), List.of()));
        }
        String session = request.sessionId() == null || request.sessionId().isBlank()
                ? "qc-" + System.currentTimeMillis() : request.sessionId();
        CaseBundle adhocBundle = null;
        List<String> warnings = List.of();
        if (request.caseData() != null) {
            try {
                AdHocCaseBundleFactory.AdHocBundle built = adhocFactory.build(request.caseData());
                adhocBundle = built.bundle();
                warnings = built.warnings();
            } catch (IllegalArgumentException e) {
                return ResponseEntity.badRequest().body(new InspectResponse(
                        "REJECTED", "LOW", "caseData 不合法：" + e.getMessage(), null, null, null,
                        "N/A", Map.of(), Map.of(), List.of()));
            }
        } else if (request.caseId() != null && !request.caseId().isBlank()
                && caseRegistry.get(request.caseId()) == null) {
            return ResponseEntity.badRequest().body(new InspectResponse(
                    "REJECTED", "LOW", "未注册的案例包 caseId=" + request.caseId(), null, null, null,
                    "N/A", Map.of(), Map.of(), List.of()));
        }
        QcResult result = qcService.inspect(request.transcript(), session,
                request.mode(), request.caseId(), adhocBundle, request.bindingPolicy());
        return ResponseEntity.ok(new InspectResponse(
                result.getVerdict(), result.getRiskLevel(), result.getSummary(),
                result, result.getApprovalId(), result.getApprovalHint(),
                result.getEngineMode(), result.getPipeline(), result.getStandard(), warnings));
    }

    /** 非同案例真实录音样本：用于演示 L2 案例绑定 fail-closed。 */
    @GetMapping("/samples/real")
    public ResponseEntity<String> realSample() {
        try (var in = getClass().getResourceAsStream("/case/samples/real_callback.txt")) {
            if (in == null) return ResponseEntity.notFound().build();
            return ResponseEntity.ok(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body("读取样本失败");
        }
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "UP", "scenario", "contract_callback_qc");
    }
}
