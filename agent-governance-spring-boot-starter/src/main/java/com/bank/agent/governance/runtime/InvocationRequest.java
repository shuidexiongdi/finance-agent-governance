package com.bank.agent.governance.runtime;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 一次智能体调用的治理请求。 */
public class InvocationRequest {

    private final String agentId;
    private final String scenario;
    private final String query;
    private final String sessionId;
    private final List<String> skills;
    private final Map<String, Object> attributes;

    private InvocationRequest(Builder builder) {
        this.agentId = builder.agentId;
        this.scenario = builder.scenario;
        this.query = builder.query;
        this.sessionId = builder.sessionId;
        this.skills = List.copyOf(builder.skills);
        this.attributes = new LinkedHashMap<>(builder.attributes);
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getAgentId() { return agentId; }
    public String getScenario() { return scenario; }
    public String getQuery() { return query; }
    public String getSessionId() { return sessionId; }
    public List<String> getSkills() { return skills; }
    public Map<String, Object> getAttributes() { return attributes; }

    public static class Builder {
        private String agentId = "agent";
        private String scenario = "default";
        private String query = "";
        private String sessionId = "local";
        private Collection<String> skills = List.of();
        private final Map<String, Object> attributes = new LinkedHashMap<>();

        public Builder agentId(String v) { this.agentId = v; return this; }
        public Builder scenario(String v) { this.scenario = v; return this; }
        public Builder query(String v) { this.query = v; return this; }
        public Builder sessionId(String v) { this.sessionId = v; return this; }
        public Builder skills(Collection<String> v) { this.skills = v == null ? List.of() : v; return this; }
        public Builder attribute(String key, Object value) { this.attributes.put(key, value); return this; }
        public InvocationRequest build() { return new InvocationRequest(this); }
    }
}
