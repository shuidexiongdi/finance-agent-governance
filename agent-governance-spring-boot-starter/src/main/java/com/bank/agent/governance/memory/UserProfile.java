package com.bank.agent.governance.memory;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 用户画像：从长期交互中提取的结构化认知，分静态/动态/行为/标签四类。
 * 注入系统提示词后可让不同用户获得差异化服务策略（对标 FinXScope UserProfile）。
 */
public class UserProfile {
    private String tenantId;
    private String userId;
    private Map<String, String> staticAttrs = new LinkedHashMap<>();
    private Map<String, String> dynamicAttrs = new LinkedHashMap<>();
    private Map<String, String> behavior = new LinkedHashMap<>();
    private Map<String, String> tags = new LinkedHashMap<>();
    private String updatedAt = java.time.Instant.now().toString();

    public UserProfile() {}

    public UserProfile(String tenantId, String userId) {
        this.tenantId = tenantId;
        this.userId = userId;
    }

    /** 供提示词注入的紧凑文本；无画像时返回空串。 */
    public String toPromptText() {
        if (staticAttrs.isEmpty() && dynamicAttrs.isEmpty()
                && behavior.isEmpty() && tags.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("【用户画像】");
        if (!staticAttrs.isEmpty()) sb.append("属性:").append(staticAttrs).append(";");
        if (!dynamicAttrs.isEmpty()) sb.append("动态:").append(dynamicAttrs).append(";");
        if (!behavior.isEmpty()) sb.append("行为:").append(behavior).append(";");
        if (!tags.isEmpty()) sb.append("标签:").append(tags).append(";");
        return sb.toString();
    }

    @JsonIgnore
    public boolean isEmpty() {
        return staticAttrs.isEmpty() && dynamicAttrs.isEmpty()
                && behavior.isEmpty() && tags.isEmpty();
    }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public Map<String, String> getStaticAttrs() { return staticAttrs; }
    public Map<String, String> getDynamicAttrs() { return dynamicAttrs; }
    public Map<String, String> getBehavior() { return behavior; }
    public Map<String, String> getTags() { return tags; }
    public String getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(String updatedAt) { this.updatedAt = updatedAt; }
}
