package com.bank.qc.web;

import com.bank.qc.model.QcResult;
import com.bank.qc.service.QcService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 契约回访质检 REST 接口。 */
@RestController
@RequestMapping("/api/qc")
public class QcController {

    private final QcService qcService;

    public QcController(QcService qcService) {
        this.qcService = qcService;
    }

    /** 质检请求体：{"transcript":"坐席：... \n客户：...", "sessionId":"s-001"} */
    public record InspectRequest(String transcript, String sessionId) {}

    public record InspectResponse(String verdict, String riskLevel, String summary,
                                  QcResult result, String approvalId, String approvalHint) {}

    @PostMapping("/inspect")
    public ResponseEntity<InspectResponse> inspect(@RequestBody InspectRequest request) {
        if (request.transcript() == null || request.transcript().isBlank()) {
            return ResponseEntity.badRequest().body(new InspectResponse(
                    "REJECTED", "LOW", "transcript 不能为空", null, null, null));
        }
        String session = request.sessionId() == null || request.sessionId().isBlank()
                ? "qc-" + System.currentTimeMillis() : request.sessionId();
        QcResult result = qcService.inspect(request.transcript(), session);
        return ResponseEntity.ok(new InspectResponse(
                result.getVerdict(), result.getRiskLevel(), result.getSummary(),
                result, result.getApprovalId(), result.getApprovalHint()));
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "UP", "scenario", "contract_callback_qc");
    }
}
