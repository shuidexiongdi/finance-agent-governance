package com.bank.agent.governance.skill;

import java.time.Instant;
import java.util.List;

/**
 * 技能的一个版本记录。
 *
 * @param skillId     技能标识（如 qc.contract_review）
 * @param version     版本号（单调递增字符串，如 v1/v2）
 * @param spec        可执行规则内容
 * @param status      ACTIVE（稳定全量）/ GRAY（灰度）/ ARCHIVED（归档）
 * @param grayTenants 灰度租户白名单；为空表示全量
 * @param gateReportId 关联的门禁报告 id（发布凭据）
 * @param gatePassed   门禁是否通过
 * @param publishedBy  发布人
 * @param createdAt    创建时间
 */
public record SkillVersion(
        String skillId,
        String version,
        SkillRuleSpec spec,
        Status status,
        List<String> grayTenants,
        String gateReportId,
        boolean gatePassed,
        String publishedBy,
        Instant createdAt) {

    public enum Status {
        ACTIVE, GRAY, ARCHIVED
    }

    public SkillVersion {
        grayTenants = grayTenants == null ? List.of() : List.copyOf(grayTenants);
    }

    public boolean appliesTo(String tenantId) {
        return switch (status) {
            case ACTIVE -> true;
            case GRAY -> tenantId != null && grayTenants.contains(tenantId);
            case ARCHIVED -> false;
        };
    }
}
