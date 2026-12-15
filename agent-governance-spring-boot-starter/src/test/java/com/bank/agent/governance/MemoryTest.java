package com.bank.agent.governance;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.memory.DefaultMemoryStore;
import com.bank.agent.governance.memory.EstimatingTokenizer;
import com.bank.agent.governance.memory.MemoryBudget;
import com.bank.agent.governance.memory.Tokenizer;
import com.bank.agent.governance.memory.MemoryMessage;
import com.bank.agent.governance.memory.MemoryService;
import com.bank.agent.governance.memory.MemoryStore;
import com.bank.agent.governance.memory.UserProfile;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

/** 三层记忆单测：STM 窗口、LTM 召回、画像提取、租户隔离。 */
class MemoryTest {

    /** 纯内存 MemoryStore，用于验证 MemoryService 编排逻辑。 */
    static class InMemStore implements MemoryStore {
        final java.util.Map<String, List<MemoryMessage>> stm = new ConcurrentHashMap<>();
        final List<MemoryMessage> ltm = new ArrayList<>();
        final java.util.Map<String, UserProfile> profiles = new ConcurrentHashMap<>();

        private String key(String t, String s) { return t + "|" + s; }

        public void appendShortTerm(MemoryMessage m) {
            stm.computeIfAbsent(key(m.getTenantId(), m.getSessionId()), k -> new ArrayList<>()).add(m);
        }
        public List<MemoryMessage> readShortTerm(String t, String s, int limit) {
            List<MemoryMessage> all = stm.getOrDefault(key(t, s), List.of());
            int from = Math.max(0, all.size() - limit);
            return new ArrayList<>(all.subList(from, all.size()));
        }
        public void saveLongTerm(MemoryMessage m) { ltm.add(m); }
        public List<MemoryMessage> recallLongTerm(String t, String u, String q, int limit) {
            List<MemoryMessage> hit = new ArrayList<>();
            for (MemoryMessage m : ltm) {
                if (t.equals(m.getTenantId()) && u.equals(m.getUserId())
                        && m.getContent() != null && q != null
                        && m.getContent().contains(q.substring(0, Math.min(4, q.length())))) hit.add(m);
            }
            return hit.subList(0, Math.min(limit, hit.size()));
        }
        public void saveProfile(UserProfile p) { profiles.put(p.getTenantId() + "|" + p.getUserId(), p); }
        public UserProfile loadProfile(String t, String u) {
            return profiles.getOrDefault(t + "|" + u, new UserProfile());
        }
    }

    private GovernanceProperties.Memory props() {
        GovernanceProperties.Memory m = new GovernanceProperties.Memory();
        m.setEnabled(true);
        m.setWindowSize(4);
        m.setLtmTopK(2);
        return m;
    }

    @Test
    void stmWindowAndLtmRecallWithProfile() {
        InMemStore store = new InMemStore();
        MemoryService svc = new MemoryService(store, props(), null, null);

        // 写入多轮：含金融偏好，触发规则回退的 LTM 沉淀与画像提取
        svc.record("bank-a", "alice", "s1",
                "客户是稳健型投资者，风险等级R2，关注债券基金，配置稳健理财方案",
                "质检结论=PASS(LOW)：合规", "t1");
        svc.record("bank-a", "alice", "s1",
                "客户风险等级R3，偏好股票基金，追求高收益", "质检结论=FAIL(HIGH)：违规", "t2");

        // STM 窗口内 4 条（2 轮 × 2）
        List<MemoryMessage> stm = store.readShortTerm("bank-a", "s1", 4);
        assertEquals(4, stm.size());
        assertEquals("user", stm.get(0).getRole());

        // LTM：金融关键词触发沉淀，内容含用户原话
        assertFalse(store.ltm.isEmpty(), "金融偏好应触发 LTM 沉淀");
        assertTrue(store.ltm.get(0).getContent().contains("客户："));
        assertTrue(store.ltm.get(0).getImportance() >= 0.5);

        // 画像提取风险等级与风格
        UserProfile p = store.loadProfile("bank-a", "alice");
        assertEquals("R3", p.getDynamicAttrs().get("风险等级"));
        assertFalse(p.isEmpty());

        // 召回：命中用户偏好片段
        MemoryService.MemoryContext ctx = svc.load("bank-a", "alice", "s1", "客户风险等级R3");
        assertFalse(ctx.getLongTerm().isEmpty(), "应按关键词召回 LTM");
        assertFalse(ctx.toPromptText().isBlank(), "记忆应可注入提示词");
    }

    @Test
    void clipPrefersSentenceBoundaryAndEstimatesTokens() {
        // 超长文本应在句子边界收尾，而不是把实体/半句话切断
        String text = "客户是稳健型投资者。风险等级R3，偏好股票基金。客户已签字确认。";
        String clipped = MemoryService.clip(text, 26);
        assertTrue(clipped.endsWith("…"), "截断后应带省略标记");
        assertTrue(clipped.contains("稳健型投资者。"), "应在句子边界保留完整语义单元");
        assertTrue(clipped.length() <= 26);

        // 短文本不动
        assertEquals("客户签字", MemoryService.clip("客户签字", 50));
        // token 估算：CJK 比 ASCII 更高
        assertTrue(MemoryMessage.estimateTokens("风险等级R3") > MemoryMessage.estimateTokens("R3"));
        assertEquals(0, MemoryMessage.estimateTokens(null));
    }

    @Test
    void promptBudgetPriorsAndEffectiveChars() {
        // 有效预算 = min(硬上限, (窗口-输出预留)/2)
        GovernanceProperties.Memory p = props();
        p.setContextWindowTokens(8192);
        p.setOutputReserveTokens(1024);
        p.setMaxMemoryChars(1200);
        assertEquals(1200, p.effectiveMemoryChars());
        p.setMaxMemoryChars(99999);
        assertEquals((8192 - 1024) / 2, p.effectiveMemoryChars(), "应受输出预留后的窗口约束");

        // 构造含三层记忆的 context：画像 + 长 STM 摘要 + 多条 LTM
        MemoryService.MemoryContext ctx = new MemoryService.MemoryContext();
        UserProfile profile = new UserProfile("bank-a", "alice");
        profile.getDynamicAttrs().put("风险等级", "R3");
        ctx.setProfile(profile);
        StringBuilder longSummary = new StringBuilder();
        for (int i = 0; i < 20; i++) longSummary.append("第").append(i).append("轮客户咨询基金产品费率与风险等级R3，坐席已完整告知。");
        ctx.setSummary(longSummary.toString());
        List<MemoryMessage> ltm = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            MemoryMessage m = new MemoryMessage("bank-a", "alice", "s", "assistant",
                    "历史片段" + i + "：客户关注基金与理财，风险等级R3，已签字确认全部内容。", Instant.now());
            ltm.add(m);
        }
        ctx.setLongTerm(ltm);

        String full = ctx.toPromptText();
        String budgeted = ctx.toPromptText(120);
        assertTrue(budgeted.length() <= 120, "裁剪后不应超预算");
        assertTrue(budgeted.contains("【用户画像】"), "画像 P2 应始终保留");
        assertTrue(budgeted.length() < full.length(), "预算版应显著短于全量");
        int ltmCountInBudget = budgeted.split("历史片段", -1).length - 1;
        int ltmCountInFull = full.split("历史片段", -1).length - 1;
        assertTrue(ltmCountInBudget < ltmCountInFull, "超预算时 P4 历史条目应先被裁剪");
        assertTrue(budgeted.contains("…"), "裁剪处应有省略标记");
        assertEquals("", ctx.toPromptText(0), "零预算返回空");
    }

    @Test
    void layeredTokenBudgetIsolatesPrioritiesAndReportsUsage() {
        GovernanceProperties.Memory p = props();
        p.setMaxMemoryTokens(100);
        p.setStructureReserveTokens(0);
        p.setProfileTokenRatio(0.2);
        p.setShortTermTokenRatio(0.3);
        p.setLongTermTokenRatio(0.5);
        MemoryService svc = new MemoryService(new InMemStore(), p, null, null);

        MemoryService.MemoryContext ctx = new MemoryService.MemoryContext();
        UserProfile profile = new UserProfile("bank-a", "alice");
        profile.getDynamicAttrs().put("风险等级", "R3");
        ctx.setProfile(profile);
        StringBuilder summary = new StringBuilder();
        for (int i = 0; i < 30; i++) summary.append("第").append(i).append("轮客户咨询基金费率与风险等级R3，坐席已完整告知。");
        ctx.setSummary(summary.toString());
        List<MemoryMessage> ltm = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ltm.add(new MemoryMessage("bank-a", "alice", "s", "assistant",
                    "历史片段" + i + "：客户关注基金理财，风险等级R3，已签字确认全部内容。", Instant.now()));
        }
        ctx.setLongTerm(ltm);

        MemoryBudget budget = svc.createBudget();
        assertNotNull(budget, "启用 token 预算后应返回分层预算");
        assertEquals(100, budget.getTotalTokens());
        assertEquals(20, budget.getProfileTokens());
        assertEquals(30, budget.getShortTermTokens());
        assertEquals(50, budget.getLongTermTokens());

        String text = ctx.toPromptText(budget, new EstimatingTokenizer());
        assertFalse(text.isBlank());
        assertTrue(text.contains("【用户画像】"), "P2 画像独立额度，不应被 P3/P4 挤掉");
        assertTrue(text.contains("【近期对话】"), "P3 近期对话应有独立额度");
        assertTrue(text.contains("【相关历史】"), "P4 相关历史应有独立额度");
        assertTrue(budget.getUsedProfileTokens() <= budget.getProfileTokens(), "P2 不超额度");
        assertTrue(budget.getUsedShortTermTokens() <= budget.getShortTermTokens(), "P3 不超额度");
        assertTrue(budget.getUsedLongTermTokens() <= budget.getLongTermTokens(), "P4 不超额度");
        assertTrue(budget.isClippedShortTerm(), "超长摘要应被裁剪");
        assertTrue(budget.isClippedLongTerm(), "超额历史应被裁剪");
        assertTrue(budget.getUsedTotalTokens() <= budget.getUsableTokens(), "总用量不超可用预算");
        assertFalse(budget.toStatsMap().isEmpty(), "应暴露可观测统计");
    }

    @Test
    void customTokenizerOverridesCountingAndClip() {
        // 模拟业务方注入的"精确" tokenizer：每个汉字算 2 token，演示可插拔
        Tokenizer precise = new Tokenizer() {
            @Override
            public int count(String text) {
                if (text == null) return 0;
                int n = 0;
                for (int i = 0; i < text.length(); i++) {
                    char c = text.charAt(i);
                    n += (c >= 0x4E00 && c <= 0x9FFF) ? 2 : 1;
                }
                return n;
            }
        };
        String text = "客户风险等级R3，偏好股票基金，已签字确认全部条款内容。";
        String clipped = precise.clip(text, 10);
        assertTrue(clipped.endsWith("…"), "自定义 tokenizer 的 clip 应生效");
        assertTrue(precise.count(clipped) <= 10, "裁剪结果应遵守自定义计数口径");
        assertTrue(new EstimatingTokenizer().count(text) != precise.count(text),
                "自定义实现应与默认估算口径不同，证明可替换");

        // 验证注入自定义 tokenizer 后 MemoryService 写入口径随之改变
        InMemStore store = new InMemStore();
        GovernanceProperties.Memory p = props();
        MemoryService svc = new MemoryService(store, p, null, null, precise);
        svc.record("t", "u", "s", "客户风险等级R3", "结论=PASS", "trace");
        MemoryMessage first = store.readShortTerm("t", "s", 10).get(0);
        assertEquals(precise.count("客户风险等级R3"), first.getTokens(),
                "落库 token 应走注入的 tokenizer 口径");
    }

    @Test
    void tenantIsolationOnMemoryStore() {
        InMemStore store = new InMemStore();
        MemoryService svc = new MemoryService(store, props(), null, null);
        svc.record("bank-a", "u1", "s1", "客户关注基金", "结论=PASS", "t1");
        svc.record("bank-b", "u1", "s1", "客户关注保险", "结论=PASS", "t2");

        assertEquals(2, store.readShortTerm("bank-a", "s1", 10).size());
        assertEquals(2, store.readShortTerm("bank-b", "s1", 10).size());
        // 召回 bank-a 不应看到 bank-b 的 LTM
        List<MemoryMessage> a = store.recallLongTerm("bank-a", "u1", "客户关注基金", 5);
        assertTrue(a.stream().allMatch(m -> "bank-a".equals(m.getTenantId())));
        assertFalse(store.loadProfile("bank-b", "u1").equals(store.loadProfile("bank-a", "u1")));
    }

    @Test
    void jdbcStorePersistsLtmAndProfileWithDialect() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:memstore-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        DefaultMemoryStore store = new DefaultMemoryStore(null, jdbc, new ObjectMapper(),
                "agent:memory:", Duration.ofSeconds(60));

        MemoryMessage m = new MemoryMessage("bank-a", "u1", "s1", "assistant", "客户偏好稳健型基金", Instant.now());
        m.setId(UUID.randomUUID().toString());
        m.setImportance(0.8);
        store.saveLongTerm(m);
        List<MemoryMessage> hit = store.recallLongTerm("bank-a", "u1", "客户偏好稳健型基金", 3);
        assertEquals(1, hit.size());
        assertEquals("客户偏好稳健型基金", hit.get(0).getContent());

        UserProfile p = new UserProfile("bank-a", "u1");
        p.getTags().put("风格", "稳健型");
        store.saveProfile(p);
        assertEquals("稳健型", store.loadProfile("bank-a", "u1").getTags().get("风格"));

        // 租户隔离：bank-b 召回不到 bank-a 的记录
        assertTrue(store.recallLongTerm("bank-b", "u1", "客户偏好稳健型基金", 3).isEmpty());
    }
}
