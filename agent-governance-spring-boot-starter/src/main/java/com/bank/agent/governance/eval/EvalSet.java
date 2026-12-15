package com.bank.agent.governance.eval;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** 评测集：带版本的可复用用例集合，支持基线版本与候选版本对比。 */
public class EvalSet {

    private String name;
    private String version;
    private String scenario;
    private String description;
    private List<EvalCase> cases = new ArrayList<>();
    private Instant createdAt = Instant.now();

    public EvalSet() {}

    public EvalSet(String name, String version, String scenario, String description,
                   List<EvalCase> cases, Instant createdAt) {
        this.name = name;
        this.version = version;
        this.scenario = scenario;
        this.description = description;
        this.cases = cases == null ? new ArrayList<>() : new ArrayList<>(cases);
        this.createdAt = createdAt == null ? Instant.now() : createdAt;
    }

    public List<EvalCase> enabledCases() {
        return cases.stream().filter(EvalCase::enabled).toList();
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public String getScenario() { return scenario; }
    public void setScenario(String scenario) { this.scenario = scenario; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public List<EvalCase> getCases() { return cases; }
    public void setCases(List<EvalCase> cases) { this.cases = cases == null ? new ArrayList<>() : new ArrayList<>(cases); }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
