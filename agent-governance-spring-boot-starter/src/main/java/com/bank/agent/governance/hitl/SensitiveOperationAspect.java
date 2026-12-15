package com.bank.agent.governance.hitl;

import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.common.AccessDeniedException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;

/**
 * @Sensitive 切面：拦截敏感工具，挂起等待审批；审批通过后放行。
 * 注意：被拦截方法的副作用必须幂等，因为恢复执行时节点会重跑。
 */
@Aspect
public class SensitiveOperationAspect {

    private static final Logger log = LoggerFactory.getLogger(SensitiveOperationAspect.class);

    private final ApprovalService approvalService;
    private final ObjectMapper objectMapper;

    public SensitiveOperationAspect(ApprovalService approvalService, ObjectMapper objectMapper) {
        this.approvalService = approvalService;
        this.objectMapper = objectMapper;
    }

    @Around("@annotation(sensitive)")
    public Object around(ProceedingJoinPoint pjp, Sensitive sensitive) throws Throwable {
        MethodSignature signature = (MethodSignature) pjp.getSignature();
        String tool = sensitive.value().isEmpty()
                ? signature.getMethod().getName() : sensitive.value();
        String argsDigest = AuditLogger.digest(safeArgs(pjp.getArgs()));

        ApprovalRequest request = approvalService.request(tool, argsDigest,
                sensitive.level(), sensitive.approverRole(), sensitive.reason());

        switch (request.getStatus()) {
            case APPROVED -> {
                try {
                    return pjp.proceed();
                } finally {
                    approvalService.consume(request.getId());
                }
            }
            case REJECTED -> throw new AccessDeniedException("敏感操作被拒绝: " + request.getId());
            case EXPIRED -> throw new AccessDeniedException("审批已过期: " + request.getId());
            default -> throw new ApprovalRequiredException(request.getId(), tool);
        }
    }

    private String safeArgs(Object[] args) {
        try {
            return objectMapper.writeValueAsString(Arrays.asList(args));
        } catch (Exception e) {
            log.warn("参数序列化失败，使用 toString 摘要", e);
            return Arrays.toString(args);
        }
    }
}
