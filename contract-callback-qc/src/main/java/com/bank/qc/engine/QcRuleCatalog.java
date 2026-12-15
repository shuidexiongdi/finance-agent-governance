package com.bank.qc.engine;

import com.bank.agent.governance.skill.SkillRuleSpec;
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
import java.util.Optional;

/**
 * 真实质检规则目录：从 Excel 识别结果数据化的 25 条扣分规则。
 *
 * <p>规则是数据而非硬编码：SkillRuleSpec 的 mandatory 以规则编号为 key、锚点为 value，
 * 使 SkillsHub 的版本/灰度/回滚能真实改变"启用哪些规则、用什么锚点命中"。</p>
 */
@Component
public class QcRuleCatalog {

    private static final Logger log = LoggerFactory.getLogger(QcRuleCatalog.class);
    private static final String RESOURCE = "rules/deduction-rules.json";

    private final List<DeductionRule> rules;
    private final String title;
    private final String source;
    private final String version;

    public QcRuleCatalog(ObjectMapper objectMapper) {
        RulesFile file;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("规则资源缺失: " + RESOURCE);
            file = objectMapper.readValue(in, RulesFile.class);
        } catch (Exception e) {
            throw new IllegalStateException("加载真实质检规则失败: " + RESOURCE, e);
        }
        this.title = file.title;
        this.source = file.source;
        this.version = file.version;
        this.rules = List.copyOf(file.rules);
        log.info("真实质检规则已加载: title={} version={} count={} source={}",
                title, version, rules.size(), source);
    }

    public List<DeductionRule> rules() { return rules; }

    public Optional<DeductionRule> findById(String id) {
        if (id == null) return Optional.empty();
        return rules.stream().filter(r -> r.id.equalsIgnoreCase(id)).findFirst();
    }

    public List<DeductionRule> byDirectory(String directory) {
        return rules.stream().filter(r -> r.directory.equals(directory)).toList();
    }

    public int size() { return rules.size(); }

    /** 生成 SkillsHub v1 基线：25 条真实规则 + 从规则原文提取的确定性禁用话术。 */
    public SkillRuleSpec defaultSpec() {
        Map<String, List<String>> mandatory = new LinkedHashMap<>();
        for (DeductionRule r : rules) {
            mandatory.put(r.id, r.anchors);
        }
        Map<String, String> forbidden = new LinkedHashMap<>();
        forbidden.put("现金价值大于您所交的保费", "R23：错误告知现金价值大于保费");
        forbidden.put("不会对保险有影响", "R24：错误告知信息错误无影响");
        forbidden.put("保本保息", "材料外的通用合规兜底：承诺本金或收益安全");
        forbidden.put("稳赚不赔", "材料外的通用合规兜底：承诺确定性收益");
        forbidden.put("零风险", "材料外的通用合规兜底：否认投资风险");
        return new SkillRuleSpec(mandatory, forbidden,
                "请依据新契约回访真实扣分规则对转写文本质检，输出 JSON（verdict/riskLevel/summary/mandatoryItems/issues）：\n{{TRANSCRIPT}}",
                "真实规则 v" + version + "（" + title + "，25 条扣分规则）");
    }

    /** 按 spec 的 mandatory 选出本次生效的规则；spec 可直接改规则锚点或停用规则。 */
    public List<DeductionRule> effectiveRules(SkillRuleSpec spec) {
        if (spec == null) return rules;
        Map<String, List<String>> enabled = spec.mandatory();
        List<DeductionRule> effective = new ArrayList<>();
        for (DeductionRule r : rules) {
            if (!enabled.containsKey(r.id)) continue;
            List<String> anchors = enabled.get(r.id);
            effective.add(anchors == null || anchors.isEmpty() ? r : r.withAnchors(anchors));
        }
        return effective;
    }

    public DeductionRule withSpecAnchors(DeductionRule rule, SkillRuleSpec spec) {
        if (spec == null || !spec.mandatory().containsKey(rule.id)) return rule;
        List<String> anchors = spec.mandatory().get(rule.id);
        return anchors == null || anchors.isEmpty() ? rule : rule.withAnchors(anchors);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RulesFile {
        public String title;
        public String source;
        public String version;
        public List<DeductionRule> rules = new ArrayList<>();
    }

    /** 单条真实扣分规则；anchors 为从规则原文提炼的机器命中锚点。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DeductionRule(
            String id, String directory, String rawNo, String item, String deduction,
            String note, String question, String answer, List<String> anchors, String responseRule) {

        public DeductionRule {
            anchors = anchors == null ? List.of() : List.copyOf(anchors);
        }

        public DeductionRule withAnchors(List<String> newAnchors) {
            return new DeductionRule(id, directory, rawNo, item, deduction, note,
                    question, answer, newAnchors, responseRule);
        }

        public String label() {
            return id + (rawNo == null ? "" : " " + rawNo) + " " + directory;
        }

        public String anchorsLower() {
            return String.join("|", anchors).toLowerCase(Locale.ROOT);
        }
    }
}
