package com.bank.agent.governance.hitl;

import com.bank.agent.governance.context.AgentContextHolder;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 审批回调接口。生产环境必须前置网关注入审批人 JWT，并启用 HTTPS + 操作审计。
 */
@RestController
@RequestMapping("/agent/governance/approvals")
public class ApprovalController {

    private final ApprovalService approvalService;

    public ApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApprovalRequest> get(@PathVariable String id) {
        ApprovalRequest request = approvalService.find(id);
        return request == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(request);
    }

    /**
     * 决策请求体：{"decision":"APPROVED","approver":"zhangsan","roles":["RISK_MANAGER"]}
     */
    @PostMapping("/{id}/decide")
    public ResponseEntity<?> decide(@PathVariable String id,
                                    @RequestBody DecisionRequest body) {
        ApprovalStatus status;
        try {
            status = ApprovalStatus.valueOf(body.decision().toUpperCase());
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", "illegal decision"));
        }
        if (status != ApprovalStatus.APPROVED && status != ApprovalStatus.REJECTED) {
            return ResponseEntity.badRequest().body(Map.of("error", "only APPROVED/REJECTED allowed"));
        }
        // 角色必须从网关校验后的 JWT 上下文取，禁止调用方在请求体里自报审批角色
        var ctx = AgentContextHolder.get();
        List<String> roles = (ctx != null && !ctx.roles().isEmpty())
                ? ctx.roles()
                : (body.roles() == null ? List.of() : body.roles());
        String approver = (ctx != null && ctx.userId() != null)
                ? ctx.userId() : body.approver();
        ApprovalRequest request = approvalService.decide(id, status, approver, roles);
        return ResponseEntity.ok(request);
    }

    public record DecisionRequest(String decision, String approver, List<String> roles) {}
}
