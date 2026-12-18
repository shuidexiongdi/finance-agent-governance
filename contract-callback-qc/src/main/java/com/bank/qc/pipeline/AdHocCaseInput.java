package com.bank.qc.pipeline;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/**
 * 自建案例输入（快速验证 / 评测 / 诊断用）。
 *
 * <p>支持两种等价形态：
 * ① 表格化文本（policyText / scriptText，直接从 Excel 粘贴「字段｜值」「题号｜题目｜话术」）；
 * ② 结构化参数（policyData / standardQuestions，供外部系统送审）。
 * 两者同时给出时以结构化参数为准。</p>
 *
 * <p>约束：这里只做「格式转换 + 显式派生」，不做任何语义猜测；
 * 缺失的权威字段一律登记为数据缺口，由 L4b 转人工，不得由 LLM 补全。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AdHocCaseInput(
        String caseId,
        String version,
        /** 保单/客户信息文本：每行「字段：值」，支持 ： : = | 制表符 分隔。 */
        String policyText,
        /** 结构化保单/客户信息：字段名 -> 值。 */
        Map<String, String> policyData,
        /** 标准话术文本：每行一题，支持「题号｜题目名称｜标准话术｜勾选状态」或「题号：标准话术」。 */
        String scriptText,
        /** 结构化标准话术。 */
        List<QuestionInput> standardQuestions,
        /** 显式绑定键（不填则按字段名自动派生）。 */
        Map<String, String> bindingKeys,
        /** 话术模板渲染值（不填则自动派生）。 */
        Map<String, String> templateValues,
        /** 脱敏/占位白名单（不填则自动识别 *、（空）、XX 等）。 */
        List<String> maskWhitelist,
        /** 显式登记的数据缺口。 */
        List<String> dataGaps,
        /** 口径冲突备注：统一按 MANUAL_CONFIRM 登记，不自动判违规。 */
        List<String> conflictNotes,
        /** 结构化的问卷勾选结果：题号（支持「8」「第8题」）-> 勾选值；覆盖话术行中的勾选列。 */
        Map<String, String> checkedResults) {

    /** 兼容旧调用方：不提供独立勾选结果时按话术内的 checked 字段处理。 */
    public AdHocCaseInput(String caseId, String version, String policyText, Map<String, String> policyData,
                          String scriptText, List<QuestionInput> standardQuestions,
                          Map<String, String> bindingKeys, Map<String, String> templateValues,
                          List<String> maskWhitelist, List<String> dataGaps, List<String> conflictNotes) {
        this(caseId, version, policyText, policyData, scriptText, standardQuestions,
                bindingKeys, templateValues, maskWhitelist, dataGaps, conflictNotes, null);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QuestionInput(
            Integer no,
            String name,
            /** 标准话术（同时作为逐字话术与模板，自建案例不做占位符抽取）。 */
            String script,
            String verbatim,
            String checked,
            Boolean abnormal,
            List<String> options) {}
}
