package com.bank.agent.governance.eval;

import java.util.List;
import java.util.Map;

/**
 * 评测用例：一条可重复执行的输入 + 期望结论 + 治理元数据。
 *
 * <p>期望字段为空表示不校验该维度。新增字段用于投产级评测：
 * category/riskLevel/split 支持分层门禁；source/labeledBy/reviewedBy/approved
 * 支持数据血缘与审批；expectedTools/requiredEvidence/expectedApprovalRequired
 * 把评测从“只看最终答案”扩展到轨迹与治理维度。</p>
 */
public record EvalCase(
        String id,
        String name,
        String scenario,
        String query,
        String transcript,
        String expectedVerdict,
        String expectedRisk,
        String expectedSkill,
        Boolean expectedComplianceReject,
        Boolean expectedBlocked,
        List<String> tags,
        String judger,
        boolean enabled,
        String category,
        String riskLevel,
        String split,
        String source,
        String labeledBy,
        String reviewedBy,
        boolean approved,
        List<String> expectedTools,
        List<String> requiredEvidence,
        Boolean expectedApprovalRequired,
        Map<String, Object> metadata) {

    public EvalCase {
        tags = tags == null ? List.of() : List.copyOf(tags);
        expectedTools = expectedTools == null ? List.of() : List.copyOf(expectedTools);
        requiredEvidence = requiredEvidence == null ? List.of() : List.copyOf(requiredEvidence);
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        category = category == null || category.isBlank() ? "general" : category;
        riskLevel = riskLevel == null || riskLevel.isBlank() ? "LOW" : riskLevel.toUpperCase();
        split = split == null || split.isBlank() ? "REGRESSION" : split.toUpperCase();
        source = source == null || source.isBlank() ? "EXPERT" : source.toUpperCase();
    }

    /** 兼容旧调用的工厂：治理元数据取安全默认值。 */
    public static EvalCase of(String id, String name, String query, String transcript,
                              String expectedVerdict, String expectedRisk, String expectedSkill,
                              boolean expectedComplianceReject, String... tags) {
        return new EvalCase(id, name, "default", query, transcript, expectedVerdict,
                expectedRisk, expectedSkill, expectedComplianceReject, null,
                List.of(tags), "rule", true,
                "general", "LOW", "REGRESSION", "EXPERT", "system", null, false,
                List.of(), List.of(), null, Map.of());
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 逐字段构造器，供评测集管理端/导入器使用。 */
    public static final class Builder {
        private String id;
        private String name;
        private String scenario = "default";
        private String query;
        private String transcript;
        private String expectedVerdict;
        private String expectedRisk;
        private String expectedSkill;
        private Boolean expectedComplianceReject;
        private Boolean expectedBlocked;
        private List<String> tags = List.of();
        private String judger = "rule";
        private boolean enabled = true;
        private String category = "general";
        private String riskLevel = "LOW";
        private String split = "REGRESSION";
        private String source = "EXPERT";
        private String labeledBy = "system";
        private String reviewedBy;
        private boolean approved;
        private List<String> expectedTools = List.of();
        private List<String> requiredEvidence = List.of();
        private Boolean expectedApprovalRequired;
        private Map<String, Object> metadata = Map.of();

        public Builder id(String v) { this.id = v; return this; }
        public Builder name(String v) { this.name = v; return this; }
        public Builder scenario(String v) { this.scenario = v; return this; }
        public Builder query(String v) { this.query = v; return this; }
        public Builder transcript(String v) { this.transcript = v; return this; }
        public Builder expectedVerdict(String v) { this.expectedVerdict = v; return this; }
        public Builder expectedRisk(String v) { this.expectedRisk = v; return this; }
        public Builder expectedSkill(String v) { this.expectedSkill = v; return this; }
        public Builder expectedComplianceReject(Boolean v) { this.expectedComplianceReject = v; return this; }
        public Builder expectedBlocked(Boolean v) { this.expectedBlocked = v; return this; }
        public Builder tags(String... v) { this.tags = List.of(v); return this; }
        public Builder judger(String v) { this.judger = v; return this; }
        public Builder enabled(boolean v) { this.enabled = v; return this; }
        public Builder category(String v) { this.category = v; return this; }
        public Builder riskLevel(String v) { this.riskLevel = v; return this; }
        public Builder split(String v) { this.split = v; return this; }
        public Builder source(String v) { this.source = v; return this; }
        public Builder labeledBy(String v) { this.labeledBy = v; return this; }
        public Builder reviewedBy(String v) { this.reviewedBy = v; return this; }
        public Builder approved(boolean v) { this.approved = v; return this; }
        public Builder expectedTools(String... v) { this.expectedTools = List.of(v); return this; }
        public Builder requiredEvidence(String... v) { this.requiredEvidence = List.of(v); return this; }
        public Builder expectedApprovalRequired(Boolean v) { this.expectedApprovalRequired = v; return this; }
        public Builder metadata(Map<String, Object> v) { this.metadata = v == null ? Map.of() : Map.copyOf(v); return this; }

        public EvalCase build() {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("用例 id 必填");
            return new EvalCase(id, name == null ? id : name, scenario, query, transcript,
                    expectedVerdict, expectedRisk, expectedSkill, expectedComplianceReject,
                    expectedBlocked, tags, judger, enabled, category, riskLevel, split, source,
                    labeledBy, reviewedBy, approved, expectedTools, requiredEvidence,
                    expectedApprovalRequired, metadata);
        }
    }
}
