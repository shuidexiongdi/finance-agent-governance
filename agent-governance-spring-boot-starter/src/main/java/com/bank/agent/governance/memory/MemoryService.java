package com.bank.agent.governance.memory;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.observability.BizEvent;
import com.bank.agent.governance.observability.BizLogger;
import com.bank.agent.governance.observability.LayerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 三层记忆编排：STM 滑动窗口 + 摘要压缩，LTM 价值提取与关键词召回，
 * UserProfile 结构化画像更新。读写全程异步于业务主链路之外（失败不影响质检结论）。
 *
 * <p>对标 FinXScope 2.0 三层记忆；LLM 摘要/价值评分可插拔，未提供时用规则回退，
 * 保证零外部模型依赖也能运行（demo 模式）。</p>
 */
public class MemoryService {

    private static final Logger log = LoggerFactory.getLogger(MemoryService.class);

    /** LLM 摘要/价值评估回调；返回 null 时走规则回退。 */
    public interface Cognitive {
        String summarize(List<MemoryMessage> messages);
        boolean worthLongTerm(String userText, String assistantText);
    }

    private final MemoryStore store;
    private final GovernanceProperties.Memory props;
    private final BizLogger bizLogger;
    private final Cognitive cognitive;
    private final Tokenizer tokenizer;

    public MemoryService(MemoryStore store, GovernanceProperties.Memory props,
                         BizLogger bizLogger, Cognitive cognitive) {
        this(store, props, bizLogger, cognitive, new EstimatingTokenizer());
    }

    public MemoryService(MemoryStore store, GovernanceProperties.Memory props,
                         BizLogger bizLogger, Cognitive cognitive, Tokenizer tokenizer) {
        this.store = store;
        this.props = props;
        this.bizLogger = bizLogger;
        this.cognitive = cognitive;
        this.tokenizer = tokenizer == null ? new EstimatingTokenizer() : tokenizer;
    }

    /** 供业务侧按当前 token 计数口径统计文本。 */
    public int countTokens(String text) {
        return tokenizer.count(text);
    }

    /**
     * 按配置构造分层 token 预算；未启用 token 预算时返回 null（走旧的字符预算路径）。
     * 三层比例若配置异常（非正/不归一），自动归一化；全部为 0 时回退内置默认 15/35/50。
     */
    public MemoryBudget createBudget() {
        int total = props.effectiveMemoryTokens();
        if (total <= 0) return null;
        double p = Math.max(0, props.getProfileTokenRatio());
        double s = Math.max(0, props.getShortTermTokenRatio());
        double l = Math.max(0, props.getLongTermTokenRatio());
        double sum = p + s + l;
        if (sum <= 0) { p = 0.15; s = 0.35; l = 0.50; sum = 1.0; }
        int reserve = Math.max(0, props.getStructureReserveTokens());
        int usable = Math.max(0, total - reserve);
        return new MemoryBudget(total, usable,
                (int) (usable * p / sum),
                (int) (usable * s / sum),
                (int) (usable * l / sum));
    }

    /** 读取记忆上下文，供业务在调用 Agent 前注入提示词。 */
    public MemoryContext load(String tenantId, String userId, String sessionId, String query) {
        MemoryContext ctx = new MemoryContext();
        if (!props.isEnabled()) return ctx;
        List<MemoryMessage> stm = store.readShortTerm(tenantId, sessionId, props.getWindowSize());
        ctx.setShortTerm(stm);
        ctx.setSummary(compactSummary(stm));
        if (props.isLtmEnabled()) {
            ctx.setLongTerm(store.recallLongTerm(tenantId, userId, query, props.getLtmTopK()));
        }
        if (props.isProfileEnabled()) {
            ctx.setProfile(store.loadProfile(tenantId, userId));
        }
        return ctx;
    }

    /** 写入本轮交互：STM 必写；LTM 与画像按价值评估异步写入。 */
    public void record(String tenantId, String userId, String sessionId,
                       String userText, String assistantText, String traceId) {
        if (!props.isEnabled()) return;
        Instant now = Instant.now();

        MemoryMessage userMsg = new MemoryMessage(tenantId, userId, sessionId, "user", userText, now);
        userMsg.setId(UUID.randomUUID().toString());
        userMsg.setTokens(tokenizer.count(userText));
        MemoryMessage assistantMsg = new MemoryMessage(tenantId, userId, sessionId, "assistant", assistantText, now);
        assistantMsg.setId(UUID.randomUUID().toString());
        assistantMsg.setTokens(tokenizer.count(assistantText));
        store.appendShortTerm(userMsg);
        store.appendShortTerm(assistantMsg);

        // STM 超过阈值时压缩：保留摘要标记与最近窗口，避免无限增长
        List<MemoryMessage> all = store.readShortTerm(tenantId, sessionId, props.getWindowSize() * 2);
        if (all.size() >= props.getWindowSize() * 2) {
            String summary = summarize(all);
            MemoryMessage marker = new MemoryMessage(tenantId, userId, sessionId,
                    "assistant", "【对话摘要】" + summary, now);
            marker.setId(UUID.randomUUID().toString());
            marker.setImportance(0.3);
            store.saveLongTerm(marker);
            log.info("STM 压缩为摘要并沉淀 LTM tenant={} session={} chars={}",
                    tenantId, sessionId, summary.length());
        }

        double importance = scoreImportance(userText, assistantText);
        boolean worth = cognitive != null && cognitive.worthLongTerm(userText, assistantText);
        // 无 LLM 时用规则回退判断是否值得沉淀（含金融实体/偏好/长文本）
        if (cognitive == null) {
            worth = importance >= 0.5;
        }
        if (worth && props.isLtmEnabled()) {
            // LTM 内容带上用户原话，便于后续按语义/关键词召回（结论摘要单独保留）
            String ltmContent = "客户：" + (userText == null ? "" : userText)
                    + "｜结论：" + (assistantText == null ? "" : assistantText);
            assistantMsg.setContent(ltmContent.length() > 500 ? ltmContent.substring(0, 500) : ltmContent);
            assistantMsg.setImportance(Math.max(importance, 0.3));
            store.saveLongTerm(assistantMsg);
            log.info("LTM 已沉淀 tenant={} user={} importance={}", tenantId, userId, assistantMsg.getImportance());
        }
        if (props.isProfileEnabled()) {
            updateProfile(tenantId, userId, userText);
        }
        if (bizLogger != null) {
            bizLogger.log(BizEvent.of(LayerType.KNOWLEDGE, "memory.write")
                    .traceId(traceId).tenantId(tenantId).userId(userId).sessionId(sessionId)
                    .message("stm appended, ltmWorth=" + worth));
        }
    }

    private String summarize(List<MemoryMessage> messages) {
        if (cognitive != null) {
            String s = cognitive.summarize(messages);
            if (s != null && !s.isBlank()) return s;
        }
        // 规则回退：拼接最近消息的前若干字，避免长文本
        StringBuilder sb = new StringBuilder();
        int n = Math.min(messages.size(), 6);
        for (int i = messages.size() - n; i < messages.size(); i++) {
            String c = messages.get(i).getContent();
            if (c == null) continue;
            sb.append(c.length() > 40 ? c.substring(0, 40) + "…" : c).append(" ");
        }
        return sb.toString().trim();
    }

    private static double scoreImportance(String user, String assistant) {
        String combined = (user == null ? "" : user) + (assistant == null ? "" : assistant);
        double score = 0.2;
        if (Pattern.compile("基金|股票|保险|理财|风险|收益|偏好|预算|资产").matcher(combined).find()) score += 0.5;
        if (combined.length() > 80) score += 0.2;
        return Math.min(1.0, score);
    }

    private void updateProfile(String tenantId, String userId, String userText) {
        if (userText == null || userText.isBlank()) return;
        UserProfile p = store.loadProfile(tenantId, userId);
        java.util.regex.Matcher risk = Pattern.compile("风险等级[:：]?\\s*([A-R]\\d)").matcher(userText);
        if (risk.find()) p.getDynamicAttrs().put("风险等级", risk.group(1));
        java.util.regex.Matcher prod = Pattern.compile("(基金|股票|理财|保险|债券)").matcher(userText);
        if (prod.find()) p.getBehavior().put("关注品类", prod.group(1));
        if (userText.contains("稳健") || userText.contains("保守")) p.getTags().put("风格", "稳健型");
        if (userText.contains("激进") || userText.contains("高收益")) p.getTags().put("风格", "激进型");
        if (p.isEmpty()) return;
        p.setTenantId(tenantId);
        p.setUserId(userId);
        store.saveProfile(p);
    }

    /** 句子边界感知的保真截断：优先在句号/分号/换行处收尾，找不到再硬截，末尾加省略标记。 */
    public static String clip(String text, int maxChars) {
        if (text == null || text.isEmpty()) return "";
        if (maxChars <= 0) return "";
        if (text.length() <= maxChars) return text;
        int limit = Math.max(1, maxChars - 1); // 留 1 字符给省略标记
        int cut = -1;
        char[] boundaries = {'。', '！', '？', '；', ';', '\n', '，', ','};
        // 从截断点向前找最近的语义边界，但至少保留 40% 内容避免过短
        int floor = (int) (limit * 0.4);
        for (int i = limit - 1; i >= floor; i--) {
            char c = text.charAt(i);
            for (char b : boundaries) {
                if (c == b) { cut = i + 1; break; }
            }
            if (cut > 0) break;
        }
        if (cut <= 0) cut = limit;
        return text.substring(0, cut) + "…";
    }

    private static String compactSummary(List<MemoryMessage> stm) {
        if (stm.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (MemoryMessage m : stm) {
            if ("【对话摘要】".equals(m.getContent())) continue;
            String c = m.getContent();
            // 保真截断：优先在句子边界收尾，避免把"风险等级R3"截成"风险等级R"
            c = clip(c, 50);
            sb.append(m.getRole() == null ? "?" : m.getRole()).append(":").append(c).append("\n");
        }
        return sb.toString().trim();
    }

    /** 记忆读取结果，业务侧据此注入提示词。 */
    public static class MemoryContext {
        private List<MemoryMessage> shortTerm = List.of();
        private List<MemoryMessage> longTerm = List.of();
        private UserProfile profile = new UserProfile();
        private String summary = "";

        /** 无预算上限的完整版本，供治理数据观测端点展示全量记忆。 */
        public String toPromptText() {
            return toPromptText(Integer.MAX_VALUE);
        }

        /**
         * 分层 token 预算装配（推荐）：P2/P3/P4 各有独立额度，互不清占。
         * 每层用传入 tokenizer 做 token 级保真裁剪，最终文本总 token 不超过 budget.usableTokens + 结构预留。
         * 每层的实际用量与裁剪标记写入 budget，供治理数据端点观测。
         */
        public String toPromptText(MemoryBudget budget, Tokenizer tokenizer) {
            if (budget == null || tokenizer == null) return "";
            StringBuilder sb = new StringBuilder();

            // P2 画像：独立额度，优先完整保留
            String profileText = (profile == null || profile.isEmpty()) ? "" : profile.toPromptText();
            if (!profileText.isBlank()) {
                String piece = budget.clipProfile(profileText, tokenizer);
                if (!piece.isBlank()) sb.append(piece).append("\n");
            }

            // P3 近期对话：独立额度，按句保真裁剪
            if (summary != null && !summary.isBlank()) {
                String piece = budget.clipShortTerm(summary, tokenizer);
                if (!piece.isBlank()) {
                    sb.append("【近期对话】\n").append(piece).append("\n");
                }
            }

            // P4 相关历史：独立额度内逐条装配，超出即停（最先被牺牲的层）
            if (longTerm != null && !longTerm.isEmpty()) {
                boolean headerWritten = false;
                for (MemoryMessage m : longTerm) {
                    int remaining = budget.remainingLongTermTokens(tokenizer);
                    if (remaining <= 1) break;
                    String content = m.getContent() == null ? "" : m.getContent();
                    String piece = tokenizer.clip(content, remaining);
                    if (piece.isBlank()) continue;
                    if (!headerWritten) {
                        sb.append("【相关历史】\n");
                        headerWritten = true;
                    }
                    sb.append("- ").append(piece).append("\n");
                    budget.recordLongTerm(piece, tokenizer, !piece.equals(content));
                }
            }
            return sb.toString().trim();
        }

        /**
         * 按优先级装配并在预算内保真裁剪。优先级 P2 画像 > P3 近期对话 > P4 相关历史：
         * 预算不足时先牺牲 P4（逐条），再压缩 P3（按句），P2 与结构标记始终保留。
         *
         * @param maxChars 记忆段最大字符数（<=0 时返回空）
         */
        public String toPromptText(int maxChars) {
            if (maxChars <= 0) return "";
            int remaining = maxChars;
            StringBuilder sb = new StringBuilder();

            // P2 画像：短小且最稳定，优先完整保留
            String profileText = (profile == null || profile.isEmpty()) ? "" : profile.toPromptText();
            if (!profileText.isBlank()) {
                String piece = clip(profileText, remaining);
                sb.append(piece).append("\n");
                remaining -= piece.length() + 1;
            }

            // P3 近期对话摘要：按句裁剪到剩余预算的一部分，给 P4 留空间
            if (remaining > 0 && summary != null && !summary.isBlank()) {
                int stmBudget = Math.max(0, remaining / 2);
                String piece = clip(summary, stmBudget);
                if (!piece.isBlank()) {
                    String header = "【近期对话】\n";
                    sb.append(header).append(piece).append("\n");
                    remaining -= header.length() + piece.length() + 1;
                }
            }

            // P4 相关历史：逐条装配，每条按剩余预算裁剪，超预算即停（最先被牺牲）
            if (remaining > 0 && longTerm != null && !longTerm.isEmpty()) {
                String header = "【相关历史】\n";
                sb.append(header);
                remaining -= header.length();
                for (MemoryMessage m : longTerm) {
                    if (remaining <= 1) break;
                    String content = m.getContent() == null ? "" : m.getContent();
                    String piece = clip(content, remaining - 2); // 预留 "- " 前缀
                    if (piece.isBlank()) break;
                    sb.append("- ").append(piece).append("\n");
                    remaining -= piece.length() + 3;
                }
            }
            return sb.toString().trim();
        }

        public List<MemoryMessage> getShortTerm() { return shortTerm; }
        public void setShortTerm(List<MemoryMessage> shortTerm) { this.shortTerm = shortTerm; }
        public List<MemoryMessage> getLongTerm() { return longTerm; }
        public void setLongTerm(List<MemoryMessage> longTerm) { this.longTerm = longTerm; }
        public UserProfile getProfile() { return profile; }
        public void setProfile(UserProfile profile) { this.profile = profile; }
        public String getSummary() { return summary; }
        public void setSummary(String summary) { this.summary = summary; }
        public boolean isEmpty() { return shortTerm.isEmpty() && longTerm.isEmpty()
                && (profile == null || profile.isEmpty()) && (summary == null || summary.isBlank()); }
    }
}
