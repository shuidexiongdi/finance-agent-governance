package com.bank.agent.governance.eval;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 评测报告：一次跑批的结果 + 指标 + 四维度明细 + 分层切片 + 可复现环境快照。
 * 可持久化后做版本对比与门禁，不只是一个分数。
 */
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

    /** 每条用例重复运行次数；>1 时报告 pass@k 与一致性。 */
    private int runCount = 1;
    private double passAtKRate;
    private double consistencyRate;
    private Map<String, EvalSliceMetric> slices = new LinkedHashMap<>();
    private String datasetFingerprint;
    /** 行为栈快照：模型、prompt、skill、judge、运行时配置版本等。 */
    private Map<String, Object> environment = new LinkedHashMap<>();

    public EvalReport() {}

    public EvalReport(String id, String setName, String setVersion, String version,
                      String judger, String scenario, Instant createdAt,
                      EvalMetrics metrics, List<EvalCaseResult> results) {
        this(id, setName, setVersion, version, judger, scenario, createdAt, metrics, results,
                1, 0.0, 0.0, new LinkedHashMap<>(), null, new LinkedHashMap<>());
    }

    public EvalReport(String id, String setName, String setVersion, String version,
                      String judger, String scenario, Instant createdAt,
                      EvalMetrics metrics, List<EvalCaseResult> results,
                      int runCount, double passAtKRate, double consistencyRate,
                      Map<String, EvalSliceMetric> slices, String datasetFingerprint,
                      Map<String, Object> environment) {
        this.id = id;
        this.setName = setName;
        this.setVersion = setVersion;
        this.version = version;
        this.judger = judger;
        this.scenario = scenario;
        this.createdAt = createdAt;
        this.metrics = metrics;
        this.results = results == null ? new ArrayList<>() : new ArrayList<>(results);
        this.runCount = runCount;
        this.passAtKRate = passAtKRate;
        this.consistencyRate = consistencyRate;
        this.slices = slices == null ? new LinkedHashMap<>() : new LinkedHashMap<>(slices);
        this.datasetFingerprint = datasetFingerprint;
        this.environment = environment == null ? new LinkedHashMap<>() : new LinkedHashMap<>(environment);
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
    public void setResults(List<EvalCaseResult> results) {
        this.results = results == null ? new ArrayList<>() : new ArrayList<>(results);
    }
    public int getRunCount() { return runCount; }
    public void setRunCount(int runCount) { this.runCount = runCount; }
    public double getPassAtKRate() { return passAtKRate; }
    public void setPassAtKRate(double passAtKRate) { this.passAtKRate = passAtKRate; }
    public double getConsistencyRate() { return consistencyRate; }
    public void setConsistencyRate(double consistencyRate) { this.consistencyRate = consistencyRate; }
    public Map<String, EvalSliceMetric> getSlices() { return slices; }
    public void setSlices(Map<String, EvalSliceMetric> slices) {
        this.slices = slices == null ? new LinkedHashMap<>() : new LinkedHashMap<>(slices);
    }
    public String getDatasetFingerprint() { return datasetFingerprint; }
    public void setDatasetFingerprint(String datasetFingerprint) { this.datasetFingerprint = datasetFingerprint; }
    public Map<String, Object> getEnvironment() { return environment; }
    public void setEnvironment(Map<String, Object> environment) {
        this.environment = environment == null ? new LinkedHashMap<>() : new LinkedHashMap<>(environment);
    }
}
