package com.bank.agent.governance.eval;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 评测管理 API：用例集、跑批、报告、版本对比、门禁、人工标注。 */
@RestController
@RequestMapping("/agent/governance/eval")
public class EvalAdminController {

    private final EvalArtifactStore store;
    private final EvalRunner runner;
    private final EvalGate gate;
    private final Map<String, Judger> judgers;

    public EvalAdminController(EvalArtifactStore store, EvalRunner runner, EvalGate gate,
                               List<Judger> judgers) {
        this.store = store;
        this.runner = runner;
        this.gate = gate;
        this.judgers = new LinkedHashMap<>();
        judgers.forEach(j -> this.judgers.put(j.name(), j));
    }

    @PostMapping("/sets")
    public EvalSet saveSet(@RequestBody EvalSet set) {
        store.saveSet(set);
        return set;
    }

    @GetMapping("/sets")
    public List<EvalSet> listSets() {
        return store.listSets();
    }

    /** 审批评测集：审批后内容不可变，变更必须升级版本。 */
    @PostMapping("/sets/{name}/{version}/approve")
    public EvalSet approve(@PathVariable String name, @PathVariable String version,
                           @RequestBody Map<String, Object> req) {
        EvalSet set = store.findSet(name, version)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "评测集不存在"));
        set.setStatus(EvalSet.STATUS_APPROVED);
        set.setApprovedBy(String.valueOf(req.getOrDefault("approvedBy", "unknown")));
        set.setApprovedAt(Instant.now());
        set.setChangelog(String.valueOf(req.getOrDefault("changelog", "")));
        set.setFingerprint(set.computeFingerprint());
        store.saveSet(set);
        return set;
    }

    @GetMapping("/sets/{name}/{version}")
    public EvalSet getSet(@PathVariable String name, @PathVariable String version) {
        return store.findSet(name, version)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "评测集不存在"));
    }

    @PostMapping("/runs")
    public EvalReport run(@RequestBody EvalRunRequest req) {
        EvalSet set = store.findSet(req.getSetName(), req.getSetVersion())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "评测集不存在"));
        int runs = req.getRuns() <= 0 ? 1 : req.getRuns();
        EvalReport report = runner.run(set, req.getVersion(), req.getJudger(),
                runs, req.getEnvironment());
        store.saveReport(report);
        return report;
    }

    @GetMapping("/reports")
    public List<EvalReport> listReports() {
        return store.listReports();
    }

    @GetMapping("/reports/{id}")
    public EvalReport getReport(@PathVariable String id) {
        return store.findReport(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "报告不存在"));
    }

    @PostMapping("/gate")
    public GateResult gate(@RequestBody Map<String, String> req) {
        String baselineId = req.get("baselineId");
        String candidateId = req.get("candidateId");
        EvalReport baseline = store.findReport(baselineId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "基线报告不存在"));
        EvalReport candidate = store.findReport(candidateId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "候选报告不存在"));
        GateResult result = gate.evaluate(baseline, candidate);
        store.saveGateResult(result);
        return result;
    }

    @GetMapping("/gate")
    public List<GateResult> listGateResults() {
        return store.listGateResults();
    }

    @PostMapping("/labels")
    public Map<String, Object> label(@RequestBody Map<String, Object> req) {
        Judger judger = judgers.get("human");
        if (!(judger instanceof HumanJudger human)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未装配人工判定器");
        }
        String caseId = String.valueOf(req.get("caseId"));
        boolean pass = Boolean.parseBoolean(String.valueOf(req.get("pass")));
        human.label(caseId, pass, String.valueOf(req.getOrDefault("note", "")));
        return Map.of("caseId", caseId, "pass", pass, "labeled", true);
    }

    @GetMapping("/judgers")
    public List<String> judgers() {
        return List.copyOf(judgers.keySet());
    }
}
