package com.bank.qc.pipeline;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 阶段 4：灰度演练入口。apply=true 才真实走 SkillsHub 灰度/转正/回滚。 */
@RestController
@RequestMapping("/api/qc/drill")
public class RolloutDrillController {

    private final RolloutDrillService drill;

    public RolloutDrillController(RolloutDrillService drill) { this.drill = drill; }

    @GetMapping("/run")
    public Map<String, Object> dryRun() { return drill.drill(false); }

    @PostMapping("/run")
    public Map<String, Object> run(@RequestParam(defaultValue = "false") boolean apply) {
        return drill.drill(apply);
    }
}
