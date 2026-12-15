package com.bank.agent.governance.hitl;

import com.bank.agent.governance.audit.AuditEvent;
import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.common.AccessDeniedException;
import com.bank.agent.governance.common.RiskLevel;
import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 人工介入服务：挂起 → 审批 → 恢复。
 * 使用 tenant + threadKey + tool + argsDigest 做幂等键，恢复后重跑节点不会重复挂起。
 */
public class ApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    private final GovernanceProperties props;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final AuditLogger auditLogger;
    /** 阶段四-4：RBAC 策略，用于职责分离校验；旧构造器下为 null（保留兼容）。 */
    private final com.bank.agent.governance.rbac.RbacRolePolicy rbacPolicy;

    public ApprovalService(GovernanceProperties props,
                           StringRedisTemplate redis,
                           ObjectMapper objectMapper,
                           AuditLogger auditLogger) {
        this(props, redis, objectMapper, auditLogger, null, null);
    }

    /** 阶段四-4：注入 RBAC 策略与租户 Redis（职责分离 + 租户隔离）。 */
    public ApprovalService(GovernanceProperties props,
                           StringRedisTemplate redis,
                           ObjectMapper objectMapper,
                           AuditLogger auditLogger,
                           org.springframework.beans.factory.ObjectProvider<
                                   com.bank.agent.governance.tenant.TenantScopedStringRedisTemplate> scopedProvider,
                           com.bank.agent.governance.rbac.RbacRolePolicy rbacPolicy) {
        this.props = props;
        var scoped = scopedProvider == null ? null : scopedProvider.getIfAvailable();
        this.redis = scoped == null ? redis : scoped;
        this.objectMapper = objectMapper;
        this.auditLogger = auditLogger;
        this.rbacPolicy = rbacPolicy;
    }

    /**
     * 阶段三：若存在租户隔离模板（bean tenantScopedRedis）则优先使用，
     * 使审批单 key 按 tenantId 分片；否则回退到全局模板（demo/未开启隔离）。
     */
    public ApprovalService(GovernanceProperties props,
                           StringRedisTemplate redis,
                           ObjectMapper objectMapper,
                           AuditLogger auditLogger,
                           org.springframework.beans.factory.ObjectProvider<
                                   com.bank.agent.governance.tenant.TenantScopedStringRedisTemplate> scopedProvider) {
        this(props, redis, objectMapper, auditLogger, scopedProvider, null);
    }

    /**
     * 申请审批。若同一操作已有 APPROVED 记录，直接返回以放行恢复执行；
     * PENDING 返回原请求；REJECTED 抛越权异常。
     */
    public ApprovalRequest request(String tool, String argsDigest, RiskLevel risk,
                                   String approverRole, String reason) {
        AgentContext ctx = AgentContextHolder.require();
        String idemKey = props.getHitl().getKeyPrefix() + "idem:" + AuditLogger.digest(
                ctx.tenantId() + "|" + ctx.threadKey() + "|" + tool + "|" + argsDigest);

        String existingId = redis.opsForValue().get(idemKey);
        if (existingId != null) {
            ApprovalRequest existing = find(existingId);
            if (existing != null) {
                if (existing.getStatus() == ApprovalStatus.APPROVED) {
                    return existing;
                }
                if (existing.getStatus() == ApprovalStatus.PENDING) {
                    return existing;
                }
                throw new AccessDeniedException("操作已被拒绝: approvalId=" + existingId);
            }
        }

        Instant now = Instant.now();
        ApprovalRequest request = new ApprovalRequest();
        request.setId(UUID.randomUUID().toString());
        request.setTenantId(ctx.tenantId());
        request.setUserId(ctx.userId());
        request.setSessionId(ctx.sessionId());
        request.setScenario(ctx.scenario());
        request.setTraceId(ctx.traceId());
        request.setThreadKey(ctx.threadKey());
        request.setTool(tool);
        request.setArgsDigest(argsDigest);
        request.setReason(reason == null ? "" : reason);
        request.setRisk(risk);
        request.setApproverRole(approverRole);
        request.setStatus(ApprovalStatus.PENDING);
        request.setCreatedAt(now);
        request.setExpiresAt(now.plusSeconds(props.getHitl().getTimeoutSeconds()));

        save(request);
        redis.opsForValue().set(idemKey, request.getId(),
                Duration.ofSeconds(props.getHitl().getTimeoutSeconds()));

        auditLogger.record(AuditEvent.of("approval_requested")
                .scenario(ctx.scenario())
                .toolName(tool)
                .argsDigest(argsDigest)
                .risk(risk)
                .decision("PENDING")
                .decisionPath("@Sensitive -> approval " + request.getId()));
        log.info("敏感操作已挂起 tool={} approvalId={}", tool, request.getId());
        return request;
    }

    /** 审批决策；角色不合法直接拒绝。 */
    public ApprovalRequest decide(String approvalId, ApprovalStatus decision,
                                  String approver, List<String> approverRoles) {
        ApprovalRequest request = find(approvalId);
        if (request == null) {
            throw new IllegalArgumentException("审批记录不存在: " + approvalId);
        }
        if (request.getStatus() != ApprovalStatus.PENDING) {
            throw new IllegalStateException("审批已处理: " + approvalId);
        }
        if (request.getExpiresAt().isBefore(Instant.now())) {
            request.setStatus(ApprovalStatus.EXPIRED);
            save(request);
            throw new IllegalStateException("审批已过期: " + approvalId);
        }
        if (decision == ApprovalStatus.APPROVED) {
            boolean allowed = approverRoles != null && approverRoles.stream().anyMatch(role ->
                    role.equals(request.getApproverRole())
                            || props.getHitl().getApproverRoles().contains(role));
            if (!allowed) {
                throw new AccessDeniedException("审批人角色不符: " + approver);
            }
            // 阶段四-4：职责分离（SoD）
            // 1) 审批人不得是提交人本人——不能自审自批
            if (approver != null && approver.equals(request.getUserId())) {
                throw new AccessDeniedException("职责分离：审批人不能是提交人本人: " + approver);
            }
            // 2) 管理员（ADMIN）角色不得行使审批权——发配置的人不能批结论
            if (rbacPolicy != null && approverRoles != null
                    && approverRoles.stream().anyMatch(r -> "ADMIN".equalsIgnoreCase(r))
                    && !rbacPolicy.allows(approverRoles,
                        com.bank.agent.governance.rbac.RbacPermission.APPROVAL_DECIDE)) {
                throw new AccessDeniedException("职责分离：管理员角色无审批权: " + approver);
            }
        }
        request.setStatus(decision);
        request.setDecidedBy(approver);
        request.setDecidedAt(Instant.now());
        save(request);

        auditLogger.record(AuditEvent.of("approval_decided")
                .tenantId(request.getTenantId())
                .userId(request.getUserId())
                .sessionId(request.getSessionId())
                .scenario(request.getScenario())
                .traceId(request.getTraceId())
                .toolName(request.getTool())
                .argsDigest(request.getArgsDigest())
                .risk(request.getRisk())
                .decision(decision.name())
                .decisionPath("approval=" + request.getId()
                        + " approver=" + approver + " roles=" + approverRoles));
        log.info("审批完成 approvalId={} decision={} approver={}", approvalId, decision, approver);
        return request;
    }

    public ApprovalRequest find(String approvalId) {
        String json = redis.opsForValue().get(props.getHitl().getKeyPrefix() + "req:" + approvalId);
        if (json == null) {
            return null;
        }
        try {
            return objectMapper.readValue(json, ApprovalRequest.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("审批记录反序列化失败", e);
        }
    }

    /** 审批通过后消费幂等键，防止重放。 */
    public void consume(String approvalId) {
        ApprovalRequest request = find(approvalId);
        if (request == null) {
            return;
        }
        String idemKey = props.getHitl().getKeyPrefix() + "idem:" + AuditLogger.digest(
                request.getTenantId() + "|" + request.getThreadKey() + "|"
                        + request.getTool() + "|" + request.getArgsDigest());
        redis.delete(idemKey);
    }

    /** 供前端/调用方轮询审批结果。 */
    public ApprovalStatus await(String approvalId, long timeoutSeconds) {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000;
        while (System.currentTimeMillis() < deadline) {
            ApprovalRequest request = find(approvalId);
            if (request == null) {
                throw new IllegalArgumentException("审批记录不存在: " + approvalId);
            }
            if (request.getStatus() != ApprovalStatus.PENDING) {
                if (request.getExpiresAt().isBefore(Instant.now())
                        && request.getStatus() == ApprovalStatus.PENDING) {
                    return ApprovalStatus.EXPIRED;
                }
                return request.getStatus();
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待审批被中断", e);
            }
        }
        return ApprovalStatus.PENDING;
    }

    private void save(ApprovalRequest request) {
        try {
            String json = objectMapper.writeValueAsString(request);
            Duration ttl = Duration.between(Instant.now(), request.getExpiresAt());
            redis.opsForValue().set(props.getHitl().getKeyPrefix() + "req:" + request.getId(),
                    json, ttl.isNegative() ? Duration.ofSeconds(60) : ttl);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("审批记录序列化失败", e);
        }
    }
}
