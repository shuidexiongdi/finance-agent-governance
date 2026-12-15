package com.bank.agent.governance.intent;

import java.util.ArrayList;
import java.util.List;

/** intent-tree.yaml 根节点映射。 */
public class IntentTreeDocument {
    private List<IntentDefinition> intents = new ArrayList<>();

    public List<IntentDefinition> getIntents() { return intents; }
    public void setIntents(List<IntentDefinition> intents) { this.intents = intents; }
}
