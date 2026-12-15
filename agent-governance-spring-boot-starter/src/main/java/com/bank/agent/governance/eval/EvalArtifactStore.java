package com.bank.agent.governance.eval;

import java.util.List;
import java.util.Optional;

/** 评测集/报告/门禁结果的存储扩展点。生产可接评测平台或归档库。 */
public interface EvalArtifactStore {

    void saveSet(EvalSet set);

    Optional<EvalSet> findSet(String name, String version);

    List<EvalSet> listSets();

    void saveReport(EvalReport report);

    Optional<EvalReport> findReport(String id);

    List<EvalReport> listReports();

    void saveGateResult(GateResult result);

    List<GateResult> listGateResults();
}
