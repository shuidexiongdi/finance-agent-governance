package com.bank.qc.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 契约回访质检结构化结果。字段与 SKILL.md 输出契约一致。
 */
public class QcResult {

    /** PASS / FAIL / MANUAL_REVIEW */
    private String verdict;
    private String riskLevel;
    private String summary;
    private String transcriptHash;
    private int totalLines;
    private List<Issue> issues = new ArrayList<>();
    private List<CheckItem> mandatoryItems = new ArrayList<>();
    private String agentName;
    private String customerName;
    private String contractNo;
    private String productName;
    private long elapsedMs;
    private String model;
    /** HITL 挂起时回填的审批单号（FAIL 结论需合规复核）。 */
    private String approvalId;
    private String approvalHint;
    /** 本次质检实际使用的技能版本（SkillsHub 灰度/回滚证据）。 */
    private String skillVersion;
    /** 命中的真实扣分规则合计扣分（每条 30 分）。 */
    private int deduction;
    /** 客户应答分类证据（材料 Sheet2 五类词库）。 */
    private java.util.List<String> responseCategories = new ArrayList<>();
    /** 实际判定引擎：NEW_PIPELINE（L1-L5 对照管线）/ LEGACY_ENGINE（旧词表回退）。 */
    private String engineMode = "LEGACY_ENGINE";
    /** 新管线的逐层证据快照（案例绑定、题目单元、违规、人工项、门禁）。 */
    private Map<String, Object> pipeline = new java.util.LinkedHashMap<>();
    /** 标准化对外结果（qc-result/1.0：逐规则状态、证据行号、数据缺口、口径冲突）。 */
    private Map<String, Object> standard = new java.util.LinkedHashMap<>();

    public Map<String, Object> getStandard() { return standard; }
    public void setStandard(Map<String, Object> standard) { this.standard = standard; }

    public String getEngineMode() { return engineMode; }
    public void setEngineMode(String engineMode) { this.engineMode = engineMode; }
    public Map<String, Object> getPipeline() { return pipeline; }
    public void setPipeline(Map<String, Object> pipeline) { this.pipeline = pipeline; }

    public static class Issue {
        private String code;
        private String severity;
        private String quote;
        private int lineNo;
        private String detail;

        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
        public String getSeverity() { return severity; }
        public void setSeverity(String severity) { this.severity = severity; }
        public String getQuote() { return quote; }
        public void setQuote(String quote) { this.quote = quote; }
        public int getLineNo() { return lineNo; }
        public void setLineNo(int lineNo) { this.lineNo = lineNo; }
        public String getDetail() { return detail; }
        public void setDetail(String detail) { this.detail = detail; }
    }

    public static class CheckItem {
        private String code;
        private String label;
        private boolean passed;
        private String evidence;

        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
        public String getLabel() { return label; }
        public void setLabel(String label) { this.label = label; }
        public boolean isPassed() { return passed; }
        public void setPassed(boolean passed) { this.passed = passed; }
        public String getEvidence() { return evidence; }
        public void setEvidence(String evidence) { this.evidence = evidence; }
    }

    public String getVerdict() { return verdict; }
    public void setVerdict(String verdict) { this.verdict = verdict; }
    public String getRiskLevel() { return riskLevel; }
    public void setRiskLevel(String riskLevel) { this.riskLevel = riskLevel; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public String getTranscriptHash() { return transcriptHash; }
    public void setTranscriptHash(String transcriptHash) { this.transcriptHash = transcriptHash; }
    public int getTotalLines() { return totalLines; }
    public void setTotalLines(int totalLines) { this.totalLines = totalLines; }
    public List<Issue> getIssues() { return issues; }
    public void setIssues(List<Issue> issues) { this.issues = issues; }
    public List<CheckItem> getMandatoryItems() { return mandatoryItems; }
    public void setMandatoryItems(List<CheckItem> mandatoryItems) { this.mandatoryItems = mandatoryItems; }
    public String getAgentName() { return agentName; }
    public void setAgentName(String agentName) { this.agentName = agentName; }
    public String getCustomerName() { return customerName; }
    public void setCustomerName(String customerName) { this.customerName = customerName; }
    public String getContractNo() { return contractNo; }
    public void setContractNo(String contractNo) { this.contractNo = contractNo; }
    public String getProductName() { return productName; }
    public void setProductName(String productName) { this.productName = productName; }
    public long getElapsedMs() { return elapsedMs; }
    public void setElapsedMs(long elapsedMs) { this.elapsedMs = elapsedMs; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public String getApprovalId() { return approvalId; }
    public void setApprovalId(String approvalId) { this.approvalId = approvalId; }
    public String getApprovalHint() { return approvalHint; }
    public void setApprovalHint(String approvalHint) { this.approvalHint = approvalHint; }
    public String getSkillVersion() { return skillVersion; }
    public void setSkillVersion(String skillVersion) { this.skillVersion = skillVersion; }
    public int getDeduction() { return deduction; }
    public void setDeduction(int deduction) { this.deduction = deduction; }
    public java.util.List<String> getResponseCategories() { return responseCategories; }
    public void setResponseCategories(java.util.List<String> responseCategories) { this.responseCategories = responseCategories; }
}
