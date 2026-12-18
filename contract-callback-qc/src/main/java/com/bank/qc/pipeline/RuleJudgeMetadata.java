package com.bank.qc.pipeline;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 阶段 3 判定责任矩阵：judgeMode / requiredData / llmAllowed。 */
@Component
public class RuleJudgeMetadata {

    private static final String RESOURCE = "rules/rule-judge-metadata.json";
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final String version;

    public RuleJudgeMetadata(ObjectMapper objectMapper) {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("规则判定元数据缺失: " + RESOURCE);
            File f = objectMapper.readValue(in, File.class);
            this.version = f.version;
            for (Entry e : f.rules) entries.put(e.id, e);
        } catch (Exception e) {
            throw new IllegalStateException("加载规则判定元数据失败: " + RESOURCE, e);
        }
    }

    public String getVersion() { return version; }
    public Entry get(String id) { return entries.get(id); }
    public List<Entry> all() { return List.copyOf(entries.values()); }
    public List<Entry> byLayer(String layer) {
        return entries.values().stream().filter(e -> layer.equals(e.layer)).toList();
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", version);
        m.put("count", entries.size());
        m.put("byLayer", Map.of(
                "L4a", byLayer("L4a").size(),
                "L4b", byLayer("L4b").size(),
                "L4c", byLayer("L4c").size(),
                "MANUAL", byLayer("MANUAL").size()));
        m.put("llmAllowedRules", entries.values().stream().filter(e -> e.llmAllowed)
                .map(e -> e.id).toList());
        m.put("rules", entries.values().stream().map(e -> Map.<String, Object>of(
                "id", e.id, "layer", e.layer, "judgeMode", e.judgeMode,
                "requiredData", e.requiredData, "llmAllowed", e.llmAllowed,
                "reason", e.reason)).toList());
        return m;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class File {
        public String version;
        public String description;
        public List<Entry> rules = new ArrayList<>();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Entry {
        public String id;
        public String layer;
        public String judgeMode;
        public List<String> requiredData = new ArrayList<>();
        public boolean llmAllowed;
        public String reason;
    }
}
