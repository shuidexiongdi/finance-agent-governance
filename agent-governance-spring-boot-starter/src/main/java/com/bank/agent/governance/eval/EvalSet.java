package com.bank.agent.governance.eval;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 评测集：带版本、内容指纹与审批状态的可复用用例集合。
 *
 * <p>投产要求：评测集是不可变 artifact。DRAFT 可以覆盖；一旦 APPROVED/PUBLISHED，
 * 内容变化必须生成新版本，避免“同一版本号下题目被偷偷改掉”导致门禁失真。</p>
 */
public class EvalSet {

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_PUBLISHED = "PUBLISHED";

    private String name;
    private String version;
    private String scenario;
    private String description;
    private String tenantId = "default";
    private String status = STATUS_DRAFT;
    private String approvedBy;
    private Instant approvedAt;
    private String changelog;
    private String fingerprint;
    private List<EvalCase> cases = new ArrayList<>();
    private Instant createdAt = Instant.now();

    public EvalSet() {}

    /** 兼容旧构造函数，指纹按用例内容自动计算。 */
    public EvalSet(String name, String version, String scenario, String description,
                   List<EvalCase> cases, Instant createdAt) {
        this(name, version, scenario, description, "default", STATUS_DRAFT, null, null, null,
                null, cases, createdAt);
    }

    public EvalSet(String name, String version, String scenario, String description,
                   String tenantId, String status, String approvedBy, Instant approvedAt,
                   String changelog, String fingerprint, List<EvalCase> cases, Instant createdAt) {
        this.name = name;
        this.version = version;
        this.scenario = scenario;
        this.description = description;
        this.tenantId = tenantId == null ? "default" : tenantId;
        this.status = status == null ? STATUS_DRAFT : status;
        this.approvedBy = approvedBy;
        this.approvedAt = approvedAt;
        this.changelog = changelog;
        this.cases = cases == null ? new ArrayList<>() : new ArrayList<>(cases);
        this.createdAt = createdAt == null ? Instant.now() : createdAt;
        this.fingerprint = fingerprint == null || fingerprint.isBlank()
                ? computeFingerprint() : fingerprint;
    }

    public List<EvalCase> enabledCases() {
        return cases.stream().filter(EvalCase::enabled).toList();
    }

    public boolean isImmutable() {
        return STATUS_APPROVED.equals(status) || STATUS_PUBLISHED.equals(status);
    }

    /** 基于用例内容计算 SHA-256 指纹，覆盖所有会影响判定的字段。 */
    public String computeFingerprint() {
        StringBuilder sb = new StringBuilder();
        sb.append(name).append('|').append(version).append('|').append(scenario).append('|');
        cases.stream()
                .sorted(Comparator.comparing(c -> String.valueOf(c.id())))
                .forEach(c -> sb.append('[')
                        .append(s(c.id())).append(';')
                        .append(s(c.name())).append(';')
                        .append(s(c.query())).append(';')
                        .append(s(c.transcript())).append(';')
                        .append(s(c.expectedVerdict())).append(';')
                        .append(s(c.expectedRisk())).append(';')
                        .append(s(c.expectedSkill())).append(';')
                        .append(s(c.expectedComplianceReject())).append(';')
                        .append(s(c.expectedBlocked())).append(';')
                        .append(s(c.category())).append(';')
                        .append(s(c.riskLevel())).append(';')
                        .append(s(c.split())).append(';')
                        .append(s(c.source())).append(';')
                        .append(c.approved()).append(';')
                        .append(c.expectedTools()).append(';')
                        .append(c.requiredEvidence()).append(';')
                        .append(s(c.expectedApprovalRequired()))
                        .append(']'));
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static String s(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public String getScenario() { return scenario; }
    public void setScenario(String scenario) { this.scenario = scenario; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getApprovedBy() { return approvedBy; }
    public void setApprovedBy(String approvedBy) { this.approvedBy = approvedBy; }
    public Instant getApprovedAt() { return approvedAt; }
    public void setApprovedAt(Instant approvedAt) { this.approvedAt = approvedAt; }
    public String getChangelog() { return changelog; }
    public void setChangelog(String changelog) { this.changelog = changelog; }
    public String getFingerprint() { return fingerprint; }
    public void setFingerprint(String fingerprint) { this.fingerprint = fingerprint; }
    public List<EvalCase> getCases() { return cases; }
    public void setCases(List<EvalCase> cases) {
        this.cases = cases == null ? new ArrayList<>() : new ArrayList<>(cases);
        this.fingerprint = computeFingerprint();
    }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
