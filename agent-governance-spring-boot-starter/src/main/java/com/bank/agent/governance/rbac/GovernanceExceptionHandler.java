package com.bank.agent.governance.rbac;

import com.bank.agent.governance.common.AccessDeniedException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * 治理层统一异常映射：把鉴权/越权异常映射为正确的 HTTP 状态码，
 * 避免 RBAC 拒绝被误报为 500。
 */
@RestControllerAdvice
public class GovernanceExceptionHandler {

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> denied(AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                "code", 403, "error", "access_denied", "message",
                e.getMessage() == null ? "权限不足" : e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of(
                "code", 400, "error", "bad_request", "message",
                e.getMessage() == null ? "请求参数错误" : e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> conflict(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "code", 409, "error", "conflict", "message",
                e.getMessage() == null ? "状态冲突" : e.getMessage()));
    }
}
