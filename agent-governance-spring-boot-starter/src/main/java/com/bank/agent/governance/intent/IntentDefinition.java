package com.bank.agent.governance.intent;

import com.bank.agent.governance.common.RiskLevel;

import java.util.ArrayList;
import java.util.List;

/**
 * 意图树节点。intent-tree.yaml 中的一条记录。
 */
public class IntentDefinition {

    private String id;
    private String description;
    private List<String> patterns = new ArrayList<>();
    private String skill;
    private RiskLevel risk = RiskLevel.LOW;
    private boolean hitl;
    private String workflow;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public List<String> getPatterns() { return patterns; }
    public void setPatterns(List<String> patterns) { this.patterns = patterns; }

    public String getSkill() { return skill; }
    public void setSkill(String skill) { this.skill = skill; }

    public RiskLevel getRisk() { return risk; }
    public void setRisk(RiskLevel risk) { this.risk = risk; }

    public boolean isHitl() { return hitl; }
    public void setHitl(boolean hitl) { this.hitl = hitl; }

    public String getWorkflow() { return workflow; }
    public void setWorkflow(String workflow) { this.workflow = workflow; }
}
