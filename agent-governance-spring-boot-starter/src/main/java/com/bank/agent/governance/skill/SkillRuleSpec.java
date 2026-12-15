package com.bank.agent.governance.skill;

import java.util.List;
import java.util.Map;

/**
 * 技能规则集：一份可版本化、可灰度的技能"可执行内容"。
 *
 * <p>把过去硬编码在业务代码里的必检项 / 禁用话术 / 提示词模板抽象成数据，
 * 使技能可以远程发布、按租户灰度、一键回滚，且与评测门禁联动。
 *
 * @param mandatory   必检项：code -> 命中关键词列表（任一命中即视为检出）
 * @param forbidden   禁用话术：话术 -> 命中说明
 * @param promptTemplate 提示词模板（占位符 {{TRANSCRIPT}} 将被转写正文替换）
 * @param description 版本说明
 */
public record SkillRuleSpec(
        Map<String, List<String>> mandatory,
        Map<String, String> forbidden,
        String promptTemplate,
        String description) {

    public SkillRuleSpec {
        mandatory = mandatory == null ? Map.of() : Map.copyOf(mandatory);
        forbidden = forbidden == null ? Map.of() : Map.copyOf(forbidden);
        description = description == null ? "" : description;
    }

    /** 内容指纹：用于审计对比与幂等判断（同内容不产生新版本）。 */
    public String fingerprint() {
        StringBuilder sb = new StringBuilder();
        mandatory.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(e -> sb.append("M:").append(e.getKey()).append('=').append(e.getValue()).append(';'));
        forbidden.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(e -> sb.append("F:").append(e.getKey()).append('=').append(e.getValue()).append(';'));
        sb.append("P:").append(promptTemplate);
        return Integer.toHexString(sb.toString().hashCode());
    }
}
