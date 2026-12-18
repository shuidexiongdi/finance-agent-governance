package com.bank.qc.pipeline;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L1 规范化产物：显式角色轮次 + 原始行号回指 + 元信息剥离 + 案例绑定事实。
 *
 * <p>替代旧引擎「其他非空行=坐席」兜底与「时间戳并入正文」的做法，
 * 证据行号始终指向原始文本行。</p>
 */
public class NormalizedTranscript {

    public enum Role { AGENT, CUSTOMER }

    public record Turn(int originalLineNo, Role role, String timestamp, String text, String rawText) {}

    /** （0分5秒） / （1分23秒–1分35秒） 等时间戳。 */
    private static final Pattern TIMESTAMP = Pattern.compile("^[（(]\\s*\\d+分\\d+秒[^）)]*[）)]\\s*");
    private static final Pattern AGENT_LINE = Pattern.compile("^\\s*(坐席|客服|agent|bank|销售)\\s*[:：]\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CUSTOMER_LINE = Pattern.compile("^\\s*(客户|用户|customer|client)\\s*[:：]\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    /** 文件头元信息：标题行、括号包裹的客户/工号/来源/提示行、空行。 */
    private static final Pattern META_CUSTOMER = Pattern.compile("客户[:：]\\s*([^｜|）)]+)");
    private static final Pattern META_AGENT_NO = Pattern.compile("(?:回访)?工号[:：]?\\s*([0-9*]{2,10})");
    private static final Pattern META_DATE = Pattern.compile("投保日期[:：]\\s*([0-9]{4}年[0-9]{1,2}月[0-9]{1,2}日|[0-9]{4}-[0-9]{2}-[0-9]{2})");
    private static final Pattern PRODUCT_TITLE = Pattern.compile("^(.+?)\\s*[—-]\\s*客户回访语音文本\\s*$");
    private static final Pattern AGENT_NO_IN_TALK = Pattern.compile("工号\\s*([0-9]{2,10})");
    private static final Pattern CUSTOMER_IN_TALK = Pattern.compile("请问您是\\s*([\\u4e00-\\u9fa5]{2,4}(?:先生|女士))");
    /** 销售人员/代理人姓名：必须紧跟边界词，避免「通过代理人购买了我公司的…」被误抓为「购买了我」。 */
    private static final Pattern SALES_PERSON = Pattern.compile(
            "(?:销售人员|代理人)\\s*(?:是|叫)?\\s*([\\u4e00-\\u9fa5]{2,4}?)(?=购买|处|那里|那边|的|，|。|？|！|、|先生|女士|\\s|$)");

    private final int totalLines;
    private final List<Turn> turns;
    private final List<String> metaLines;
    private final Map<String, String> facts;

    public NormalizedTranscript(int totalLines, List<Turn> turns, List<String> metaLines, Map<String, String> facts) {
        this.totalLines = totalLines;
        this.turns = List.copyOf(turns);
        this.metaLines = List.copyOf(metaLines);
        this.facts = Map.copyOf(facts);
    }

    public int getTotalLines() { return totalLines; }
    public List<Turn> getTurns() { return turns; }
    public List<String> getMetaLines() { return metaLines; }
    public Map<String, String> getFacts() { return facts; }
    public String fact(String key) { return facts.get(key); }

    public List<Turn> agentTurns() { return turns.stream().filter(t -> t.role() == Role.AGENT).toList(); }
    public List<Turn> customerTurns() { return turns.stream().filter(t -> t.role() == Role.CUSTOMER).toList(); }

    /** 规范化后的连续文本（不含时间戳与元信息），供词表/对齐使用。 */
    public String normalizedText() {
        return String.join(" ", turns.stream().map(Turn::text).toList());
    }

    public String agentText() {
        return String.join(" ", agentTurns().stream().map(Turn::text).toList());
    }

    /** 行号回指：证据行号 -> 原始文本行内容。 */
    public String originalLine(int lineNo, String[] originalLines) {
        return lineNo >= 1 && lineNo <= originalLines.length ? originalLines[lineNo - 1] : "";
    }

    /** 从元信息行与坐席正文中提取案例绑定事实，不再用正则猜主体名称。 */
    static Map<String, String> extractFacts(List<String> metaLines, String agentText) {
        Map<String, String> out = new LinkedHashMap<>();
        String meta = String.join("\n", metaLines);
        // 标题行是整行匹配，需逐行处理；括号元信息行用 find 即可。
        for (String line : metaLines) {
            Matcher pm = PRODUCT_TITLE.matcher(line);
            if (pm.find()) { out.put("productName", pm.group(1).trim()); break; }
        }
        putIfFound(out, "customerMarker", META_CUSTOMER.matcher(meta));
        putIfFound(out, "agentNo", META_AGENT_NO.matcher(meta));
        putIfFound(out, "applicationDate", META_DATE.matcher(meta));
        if (!out.containsKey("customerMarker")) putIfFound(out, "customerMarker", CUSTOMER_IN_TALK.matcher(agentText));
        if (!out.containsKey("agentNo")) putIfFound(out, "agentNo", AGENT_NO_IN_TALK.matcher(agentText));
        putIfFound(out, "salesPerson", SALES_PERSON.matcher(agentText));
        return out;
    }

    private static void putIfFound(Map<String, String> out, String key, Matcher m) {
        if (m.find()) {
            String v = m.group(1).trim();
            if (!v.isEmpty()) out.put(key, v);
        }
    }

    /** 供诊断与页面展示的轮次快照。 */
    public List<Map<String, Object>> turnSnapshot() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Turn t : turns) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("lineNo", t.originalLineNo());
            row.put("role", t.role().name());
            row.put("timestamp", t.timestamp());
            row.put("text", t.text());
            rows.add(row);
        }
        return rows;
    }
}
