package com.bank.agent.governance.memory;

/**
 * 记忆注入用的 token 计数器。治理层只依赖本接口，不绑定任何具体大模型 SDK。
 *
 * <p>接入真实模型时，业务方提供一个实现 {@link #count(String)} 的 Bean 即可覆盖默认的
 * 估算实现（例如 DashScope / Qwen 的 tokenizer，或其 HTTP 计数接口）。{@link #clip(String, int)}
 * 是默认方法，基于前缀二分 + 句子边界回退，因此对任意单调增长的 tokenizer 都适用，
 * 业务方无需重复实现保真截断逻辑。</p>
 *
 * <p>为什么默认方法用前缀二分：tokenizer 的 count 对文本前缀单调不减，二分可在 O(len·log len)
 * 内找到不超预算的最长前缀，再向前找最近句子边界收尾，避免把实体（如 "风险等级R3"）截断。</p>
 */
public interface Tokenizer {

    /** 统计一段文本的 token 数。实现必须保证对文本前缀单调不减。 */
    int count(String text);

    /**
     * 在不超过 maxTokens 的前提下保真截断：优先在完整句子边界收尾，末尾加省略号。
     * 省略号本身按 1 token 预留，故搜索上界为 maxTokens - 1。
     */
    default String clip(String text, int maxTokens) {
        if (text == null || text.isEmpty() || maxTokens <= 1) return "";
        if (count(text) <= maxTokens) return text;

        int lo = 0, hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (count(text.substring(0, mid)) <= maxTokens - 1) lo = mid;
            else hi = mid - 1;
        }
        if (lo <= 0) return "";
        String prefix = text.substring(0, lo);

        // 在保留区间内从后往前找最近的语义边界，但至少保留 40% 避免过短
        int floor = (int) (lo * 0.4);
        char[] boundaries = {'。', '！', '？', '；', ';', '\n', '，', ','};
        for (int i = lo - 1; i >= floor; i--) {
            for (char b : boundaries) {
                if (prefix.charAt(i) == b) return prefix.substring(0, i + 1) + "…";
            }
        }
        return prefix + "…";
    }
}
