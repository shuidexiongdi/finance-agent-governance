package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** L3 话术模板渲染：把「跟单走、每单略有差异」建模为模板 + 单实例渲染。 */
@Component
public class QuestionTemplateRenderer {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(\\w+)}}");

    /** 渲染出本单逐字话术；缺失占位值显式登记，不允许用 LLM 补全。 */
    public RenderResult render(CaseBundle bundle) {
        List<RenderedQuestion> questions = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (CaseBundle.StandardQuestion q : bundle.standardQuestions) {
            Matcher m = PLACEHOLDER.matcher(q.template == null ? "" : q.template);
            StringBuilder sb = new StringBuilder();
            int last = 0;
            while (m.find()) {
                sb.append(q.template, last, m.start());
                String key = m.group(1);
                String value = bundle.templateValues.get(key);
                if (value == null || value.isBlank()) {
                    missing.add("题" + q.no + " 占位符 " + key);
                    sb.append("{{").append(key).append("}}");
                } else {
                    sb.append(value);
                }
                last = m.end();
            }
            sb.append(q.template.substring(last));
            String rendered = sb.toString();
            // 渲染结果必须与材料逐字话术一致（除随单要素外），否则模板抽取有误。
            boolean matchesVerbatim = q.verbatim != null && q.verbatim.equals(rendered);
            questions.add(new RenderedQuestion(q.no, q.name, rendered, q.verbatim,
                    q.template, q.placeholderKeys, q.abnormal, q.checked, matchesVerbatim));
        }
        return new RenderResult(questions, missing);
    }

    public record RenderedQuestion(int no, String name, String script, String verbatim,
                                   String template, List<String> placeholderKeys,
                                   boolean abnormal, String checked, boolean matchesVerbatim) {}

    public record RenderResult(List<RenderedQuestion> questions, List<String> missingPlaceholders) {
        public RenderedQuestion byNo(int no) {
            return questions.stream().filter(q -> q.no() == no).findFirst().orElse(null);
        }
    }

    /** 供诊断展示的占位符分布统计。 */
    public Map<String, List<Integer>> placeholderDistribution(CaseBundle bundle) {
        Map<String, List<Integer>> out = new java.util.LinkedHashMap<>();
        for (CaseBundle.StandardQuestion q : bundle.standardQuestions) {
            for (String key : q.placeholderKeys) {
                out.computeIfAbsent(key, k -> new ArrayList<>()).add(q.no);
            }
        }
        return out;
    }
}
