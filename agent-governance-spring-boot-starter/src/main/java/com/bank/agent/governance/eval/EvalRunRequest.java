package com.bank.agent.governance.eval;

import java.util.LinkedHashMap;
import java.util.Map;

/** 跑批请求：可指定重复运行次数与行为栈快照，保证结果可复现。 */
public class EvalRunRequest {

    private String setName;
    private String setVersion;
    private String version;
    private String judger = "rule";
    private int runs = 1;
    private Map<String, Object> environment = new LinkedHashMap<>();

    public EvalRunRequest() {}

    public String getSetName() { return setName; }
    public void setSetName(String setName) { this.setName = setName; }
    public String getSetVersion() { return setVersion; }
    public void setSetVersion(String setVersion) { this.setVersion = setVersion; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public String getJudger() { return judger; }
    public void setJudger(String judger) { this.judger = judger; }
    public int getRuns() { return runs; }
    public void setRuns(int runs) { this.runs = runs; }
    public Map<String, Object> getEnvironment() { return environment; }
    public void setEnvironment(Map<String, Object> environment) {
        this.environment = environment == null ? new LinkedHashMap<>() : new LinkedHashMap<>(environment);
    }
}
