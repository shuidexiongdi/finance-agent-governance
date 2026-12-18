package com.bank.qc.engine;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 客户应答分类器：基于材料 Sheet2「应答分类」五类词库，对单句客户发言分类。
 *
 * <p>支持组合应答：一句中同时出现多类词时全部检出，并按规则 R17/R18 给出处理口径——
 * 含否定应答的组合按否定处理，肯定+含糊2 按含糊处理。识别结果被截断的词条按前缀匹配。</p>
 */
@Component
public class ResponseClassifier {

    private static final Logger log = LoggerFactory.getLogger(ResponseClassifier.class);
    private static final String RESOURCE = "rules/response-categories.json";

    private final Map<String, Category> categories;
    private final List<SpecialRule> specialRules;

    public ResponseClassifier(ObjectMapper objectMapper) {
        CategoriesFile file;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("应答词库缺失: " + RESOURCE);
            file = objectMapper.readValue(in, CategoriesFile.class);
        } catch (Exception e) {
            throw new IllegalStateException("加载应答词库失败: " + RESOURCE, e);
        }
        this.categories = file.categories;
        this.specialRules = file.specialRules == null ? List.of() : file.specialRules;
        log.info("应答词库已加载: categories={} specialRules={}", categories.keySet(), specialRules.size());
    }

    /** 对一句发言分类；返回所有命中类别、命中词与处理口径。 */
    public Classification classify(String utterance) {
        Classification result = new Classification(utterance == null ? "" : utterance);
        result.labels = new LinkedHashMap<>();
        categories.forEach((k, v) -> result.labels.put(k, v.label));
        if (utterance == null || utterance.isBlank()) {
            result.types.add("NO_RESPONSE");
            result.evidence.put("NO_RESPONSE", "空发言");
            return result;
        }
        String text = normalize(utterance);
        String core = spokenCore(text);
        for (Map.Entry<String, Category> entry : categories.entrySet()) {
            String type = entry.getKey();
            Category cat = entry.getValue();
            List<String> hits = new ArrayList<>();
            for (String term : cat.allTerms()) {
                String t = normalize(term);
                if (t.isEmpty()) continue;
                // 单词短词（好/行/哦/啊/嗯）要求整句等同于该词，避免把「好的」「行了」误判为不配合/不应答；
                // 多字词用包含匹配兜住识别结果里被截断（…）的词条。
                // 口语表面形式（「嗯，是吧」「嗯，知道」）去语气词后等同于核心应答词，同样命中；
                // 否定词（不知道/不清楚/不了解）核心仍是否定词，不会因包含「知道/清楚/了解」而误判为肯定。
                boolean hit;
                if (t.length() <= 2) {
                    hit = text.equals(t) || core.equals(t);
                } else {
                    hit = text.contains(t) || core.contains(t);
                }
                if (hit) hits.add(term);
            }
            if (!hits.isEmpty()) {
                result.types.add(type);
                result.evidence.put(type, String.join("、", hits));
            }
        }
        result.evidenceByType = Map.copyOf(result.evidence);
        result.primary = primaryType(result.types);
        result.combined = result.types.size() > 1;
        result.handling = handling(result.types);
        return result;
    }

    private static String primaryType(List<String> types) {
        // R17：组合应答含否定 → 按否定处理；R18：肯定+含糊应答2 → 按含糊处理。
        if (types.contains("NEGATIVE")) return "NEGATIVE";
        if (types.contains("VAGUE")) return "VAGUE";
        if (types.contains("UNCOOPERATIVE")) return "UNCOOPERATIVE";
        if (types.contains("NO_RESPONSE")) return "NO_RESPONSE";
        if (types.contains("CLEAR")) return "CLEAR";
        return "UNKNOWN";
    }

    private static String handling(List<String> types) {
        boolean neg = types.contains("NEGATIVE");
        boolean vague = types.contains("VAGUE");
        boolean clear = types.contains("CLEAR");
        boolean unco = types.contains("UNCOOPERATIVE");
        if (neg && (clear || vague || unco)) return "R17：组合含否定应答，按否定应答处理";
        if (vague && clear) return "R18：肯定应答+含糊应答，按含糊应答处理";
        if (types.size() > 1) return "组合应答，按最高优先级类别处理";
        if (neg) return "否定应答";
        if (vague) return "含糊应答（类型3需解释后再次确认，仍如此记录为否）";
        return "单类应答";
    }

    private static String normalize(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[\\s，。！？、；：\"'“”‘’（）()]", "");
    }

    /**
     * 去语气词后的口语核心：句首「嗯/啊/哦…」与句尾「吧/啊/呀…」不改变应答语义。
     * 只从整句两端剥离，最多保留 1 个字符，避免把「嗯」「哦」这类单词应答剥空。
     */
    private static String spokenCore(String normalized) {
        String s = normalized;
        while (s.length() > 1 && FILLER_PREFIX.indexOf(s.charAt(0)) >= 0) s = s.substring(1);
        while (s.length() > 1 && MODAL_SUFFIX.indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static final String FILLER_PREFIX = "嗯啊哦呃唔唉哎";
    private static final String MODAL_SUFFIX = "吧啊呀呢嘛哈啦哦";

    /** 单句分类结果。 */
    public static class Classification {
        public final String utterance;
        public final List<String> types = new ArrayList<>();
        public final Map<String, String> evidence = new LinkedHashMap<>();
        public Map<String, String> evidenceByType = Map.of();
        public String primary = "UNKNOWN";
        public boolean combined = false;
        public String handling = "";

        public Classification(String utterance) { this.utterance = utterance; }

        public boolean is(String type) { return primary.equals(type); }
        public boolean contains(String type) { return types.contains(type); }
        public Map<String, String> labels = Map.of();

        public String typeLabel(String type) {
            return labels.getOrDefault(type, type);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class CategoriesFile {
        public Map<String, Category> categories = new LinkedHashMap<>();
        public List<SpecialRule> specialRules = new ArrayList<>();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Category {
        public String label;
        public List<String> general = new ArrayList<>();
        public Map<String, List<String>> byQuestion = new LinkedHashMap<>();
        public List<String> type1 = new ArrayList<>();
        public List<String> type2 = new ArrayList<>();
        public List<String> type3 = new ArrayList<>();
        public List<String> terms = new ArrayList<>();

        public List<String> allTerms() {
            List<String> all = new ArrayList<>();
            all.addAll(general);
            byQuestion.values().forEach(all::addAll);
            all.addAll(type1);
            all.addAll(type2);
            all.addAll(type3);
            all.addAll(terms);
            return all;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SpecialRule {
        public String id;
        public String text;
        public List<SpecialItem> items = new ArrayList<>();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SpecialItem {
        public String question;
        public List<String> answers = new ArrayList<>();
        public String recordAs;
        public boolean truncated;
    }
}
