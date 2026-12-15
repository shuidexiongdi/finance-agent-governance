package com.bank.agent.governance.eval;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** 评测报告：一次跑批的结果 + 指标 + 四维度明细，可持久化后做版本对比与门禁。 */
public class EvalReport {

    private String id;
    private String setName;
    private String setVersion;
    private String version;
    private String judger;
    private String scenario;
    private Instant createdAt = Instant.now();
    private EvalMetrics metrics;
    private List<EvalCaseResult> results = new ArrayList<>();

    public EvalReport() {}

    public EvalReport(String id, String setName, String setVersion, String version,
                      String judger, String scenario, Instant createdAt,
                      EvalMetrics metrics, List<EvalCaseResult> results) {
        this.id = id;
        this.setName = setName;
        this.setVersion = setVersion;
        this.version = version;
        this.judger = judger;
        this.scenario = scenario;
        this.createdAt = createdAt;
        this.metrics = metrics;
        this.results = results == null ? new ArrayList<>() : new ArrayList<>(results);
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getSetName() { return setName; }
    public void setSetName(String setName) { this.setName = setName; }
    public String getSetVersion() { return setVersion; }
    public void setSetVersion(String setVersion) { this.setVersion = setVersion; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public String getJudger() { return judger; }
    public void setJudger(String judger) { this.judger = judger; }
    public String getScenario() { return scenario; }
    public void setScenario(String scenario) { this.scenario = scenario; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public EvalMetrics getMetrics() { return metrics; }
    public void setMetrics(EvalMetrics metrics) { this.metrics = metrics; }
    public List<EvalCaseResult> getResults() { return results; }
    public void setResults(List<EvalCaseResult> results) { this.results = results == null ? new ArrayList<>() : new ArrayList<>(results); }
}
