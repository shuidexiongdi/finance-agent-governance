package com.bank.qc.web;

import com.bank.agent.governance.eval.EvalSet;
import com.bank.qc.eval.EvalDatasetSeeder;
import com.bank.qc.service.QcService;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 演示用：写入预置评测集、切换模拟坏规则开关（供门禁验收）。 */
@RestController
@RequestMapping("/api/eval/demo")
@Profile("demo")
public class EvalDemoController {

    private final EvalDatasetSeeder seeder;
    private final QcService qcService;

    public EvalDemoController(EvalDatasetSeeder seeder, QcService qcService) {
        this.seeder = seeder;
        this.qcService = qcService;
    }

    @PostMapping("/seed")
    public EvalSet seed(@RequestParam(defaultValue = "v1") String version) {
        return seeder.seed(version);
    }

    @PostMapping("/bad-rule")
    public Map<String, Object> badRule(@RequestParam(defaultValue = "true") boolean enabled) {
        qcService.setSimulateBadRule(enabled);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("simulateBadRule", qcService.isSimulateBadRule());
        out.put("note", enabled ? "候选版本：违规样本将被误判为 PASS" : "已恢复正确规则");
        return out;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of("simulateBadRule", qcService.isSimulateBadRule());
    }
}
