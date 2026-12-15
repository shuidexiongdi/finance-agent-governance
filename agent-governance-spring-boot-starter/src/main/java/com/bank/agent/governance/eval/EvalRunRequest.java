package com.bank.agent.governance.eval;

/** 跑批请求。 */
public class EvalRunRequest {

    private String setName;
    private String setVersion;
    private String version;
    private String judger = "rule";

    public EvalRunRequest() {}

    public String getSetName() { return setName; }
    public void setSetName(String setName) { this.setName = setName; }
    public String getSetVersion() { return setVersion; }
    public void setSetVersion(String setVersion) { this.setVersion = setVersion; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public String getJudger() { return judger; }
    public void setJudger(String judger) { this.judger = judger; }
}
