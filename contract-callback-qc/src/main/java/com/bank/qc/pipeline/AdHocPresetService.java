package com.bank.qc.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 原始案例预设加载器。
 *
 * <p>预设文件位于 {@code case/presets/*.json}，可引用工作区原始材料：
 * {@code transcriptRef} 指向回访转写文本，{@code caseDataRef} 指向既有 CaseBundle。
 * 引用而非复制，避免预设与原始材料漂移。</p>
 */
@Service
public class AdHocPresetService {

    public static final List<String> PRESET_IDS = List.of(
            "ORIGINAL-2015", "ORIGINAL-2026-YINAIHUA", "ORIGINAL-MIXED-DEMO");

    private final ObjectMapper mapper;

    public AdHocPresetService(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** 列表接口只返回元信息，不返回大段转写文本。 */
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : PRESET_IDS) {
            Map<String, Object> p = load(id);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", id);
            item.put("title", str(p.get("title")));
            item.put("note", str(p.get("note")));
            item.put("expected", str(p.get("expected")));
            item.put("hasTranscript", !resolveTranscript(p).isBlank());
            out.add(item);
        }
        return out;
    }

    /** 完整预设：transcript + caseData（均为结构化对象，页面可直接 JSON 载入）。 */
    public Map<String, Object> get(String id) {
        Map<String, Object> p = load(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("title", str(p.get("title")));
        out.put("note", str(p.get("note")));
        out.put("expected", str(p.get("expected")));
        out.put("transcript", resolveTranscript(p));
        out.put("caseData", resolveCaseData(p));
        return out;
    }

    private Map<String, Object> load(String id) {
        if (!PRESET_IDS.contains(id)) {
            throw new IllegalArgumentException("未知预设案例：" + id);
        }
        String path = "case/presets/" + id + ".json";
        try {
            ClassPathResource resource = new ClassPathResource(path);
            return mapper.readValue(resource.getInputStream(), Map.class);
        } catch (Exception e) {
            throw new IllegalStateException("预设案例读取失败：" + path + " / " + e.getMessage(), e);
        }
    }

    private String resolveTranscript(Map<String, Object> preset) {
        String inline = str(preset.get("transcript"));
        if (!inline.isBlank()) return inline;
        String ref = str(preset.get("transcriptRef"));
        return ref.isBlank() ? "" : readText(ref);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> resolveCaseData(Map<String, Object> preset) {
        Object inline = preset.get("caseData");
        if (inline instanceof Map<?, ?> m) {
            return new LinkedHashMap<>((Map<String, Object>) m);
        }
        String ref = str(preset.get("caseDataRef"));
        if (ref.isBlank()) {
            throw new IllegalArgumentException("预设案例缺少 caseData 或 caseDataRef");
        }
        Map<String, Object> src = readJson(ref);
        // 直接按 Excel 原字段/原列名保存的数据源：原样透传，不做归一化改写。
        if (src.get("policyData") instanceof Map && src.get("standardQuestions") instanceof List) {
            return new LinkedHashMap<>(src);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", str(src.get("caseId")));
        out.put("version", str(src.get("version")));
        out.put("policyData", src.get("policyData"));
        out.put("bindingKeys", src.get("bindingKeys"));
        out.put("templateValues", src.get("templateValues"));
        out.put("maskWhitelist", src.get("maskWhitelist"));
        out.put("dataGaps", src.get("dataGaps"));

        List<String> conflicts = new ArrayList<>();
        Object quality = src.get("qualityConflicts");
        if (quality instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> c && c.get("note") != null) {
                    conflicts.add(str(c.get("note")));
                }
            }
        }
        out.put("conflictNotes", conflicts);

        List<Map<String, Object>> questions = new ArrayList<>();
        Object rawQuestions = src.get("standardQuestions");
        if (rawQuestions instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> q)) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("no", q.get("no"));
                item.put("name", str(q.get("name")));
                item.put("script", str(q.get("verbatim")));
                item.put("checked", str(q.get("checked")));
                item.put("abnormal", q.get("abnormal") != null && Boolean.parseBoolean(str(q.get("abnormal"))));
                item.put("options", q.get("options"));
                questions.add(item);
            }
        }
        out.put("standardQuestions", questions);
        return out;
    }

    private String readText(String path) {
        try {
            return new String(new ClassPathResource(path).getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("预设引用文本读取失败：" + path + " / " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readJson(String path) {
        try {
            return mapper.readValue(new ClassPathResource(path).getInputStream(), Map.class);
        } catch (Exception e) {
            throw new IllegalStateException("预设引用案例读取失败：" + path + " / " + e.getMessage(), e);
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }
}
