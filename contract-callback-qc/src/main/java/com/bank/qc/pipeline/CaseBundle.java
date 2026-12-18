package com.bank.qc.pipeline;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 0 数据契约：单案例权威数据包（CaseBundle）。
 *
 * <p>把「标准话术（跟单走）」与「坐席可见的保单/客户信息」绑定为一个不可随意混用的案例单元。
 * 数据来源为两份 Excel 材料，字段与值保留原文写法（含脱敏串、字面「（空）」、截断值）。
 * 判定层只能读取本对象，不允许用 LLM 补全缺失字段。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class CaseBundle {

    public String caseId;
    public String version;
    public List<String> sources = new ArrayList<>();
    public List<String> crossHints = new ArrayList<>();
    /** 案例绑定关键字段：任一可观测且不一致即拒绝判定。 */
    public Map<String, String> bindingKeys = new LinkedHashMap<>();
    /** 话术模板渲染值（随单要素）。 */
    public Map<String, String> templateValues = new LinkedHashMap<>();
    /** 系统数据权威源：客户与保单信息 + 险种信息，键为原文字段名。 */
    public Map<String, String> policyData = new LinkedHashMap<>();
    public List<StandardQuestion> standardQuestions = new ArrayList<>();
    /** 脱敏/占位字面值，不参与校验，不得当作「表达错误」。 */
    public List<String> maskWhitelist = new ArrayList<>();
    public List<QualityConflict> qualityConflicts = new ArrayList<>();
    /** 显式登记的缺口：必须来自系统接口，不得用 LLM 猜测。 */
    public List<String> dataGaps = new ArrayList<>();

    public String systemValue(String field) {
        return policyData.get(field);
    }

    public boolean hasSystemValue(String field) {
        String v = systemValue(field);
        if (v == null || v.isBlank() || "（空）".equals(v)) return false;
        return maskWhitelist.stream().noneMatch(v::contains);
    }

    public StandardQuestion question(int no) {
        return standardQuestions.stream().filter(q -> q.no == no).findFirst().orElse(null);
    }

    /** 数据契约指纹：随资源内容变化，进审计与评测证据链。 */
    public String fingerprint() {
        StringBuilder sb = new StringBuilder(caseId).append('|').append(version);
        sb.append('|').append(bindingKeys).append('|').append(templateValues);
        sb.append('|').append(policyData);
        for (StandardQuestion q : standardQuestions) sb.append('|').append(q.no).append(':').append(q.template);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StandardQuestion {
        public int no;
        public String name;
        public boolean abnormal;
        /** 材料逐字话术，比对基准原文。 */
        public String verbatim;
        /** 抽掉随单要素后的模板，{{key}} 与 templateValues 对应。 */
        public String template;
        public List<String> placeholderKeys = new ArrayList<>();
        public List<String> options = new ArrayList<>();
        /** 截图勾选状态：部分快照，不足以权威判定勾选类规则。 */
        public String checked;
        public String screenshotSource;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class QualityConflict {
        public String id;
        public String field;
        public String systemValue;
        public String scriptValue;
        /** MANUAL_CONFIRM：降级人工确认，不自动判违规。 */
        public String resolution;
        public String note;
    }
}
