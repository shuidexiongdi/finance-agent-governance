package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

/** L1 输入契约与规范化：剥离时间戳、过滤元信息、保留原始行号回指。 */
@Component
public class TranscriptNormalizer {

    private static final java.util.regex.Pattern TIMESTAMP =
            java.util.regex.Pattern.compile("^[（(]\\s*\\d+分\\d+秒[^）)]*[）)]\\s*");
    private static final java.util.regex.Pattern AGENT_LINE =
            java.util.regex.Pattern.compile("^\\s*(坐席|客服|agent|bank|销售)\\s*[:：]\\s*(.*)$", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern CUSTOMER_LINE =
            java.util.regex.Pattern.compile("^\\s*(客户|用户|customer|client)\\s*[:：]\\s*(.*)$", java.util.regex.Pattern.CASE_INSENSITIVE);

    public NormalizedTranscript normalize(String transcript) {
        if (transcript == null || transcript.isBlank()) {
            return new NormalizedTranscript(0, List.of(), List.of(), Map.of());
        }
        String[] lines = transcript.split("\\R", -1);
        List<NormalizedTranscript.Turn> turns = new ArrayList<>();
        List<String> metaLines = new ArrayList<>();
        List<String> unclassified = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            String line = raw.strip();
            if (line.isEmpty()) continue;
            if (isMeta(line)) {
                metaLines.add(line);
                continue;
            }
            Matcher am = AGENT_LINE.matcher(line);
            Matcher cm = CUSTOMER_LINE.matcher(line);
            String body;
            NormalizedTranscript.Role role;
            if (am.matches()) { role = NormalizedTranscript.Role.AGENT; body = am.group(2); }
            else if (cm.matches()) { role = NormalizedTranscript.Role.CUSTOMER; body = cm.group(2); }
            else {
                // 不再兜底为坐席：无显式角色标记的行登记为不可判定，避免元信息污染对话轮次。
                unclassified.add("L" + (i + 1) + " " + line);
                metaLines.add(line);
                continue;
            }
            Matcher ts = TIMESTAMP.matcher(body);
            boolean hasTimestamp = ts.find();
            String timestamp = hasTimestamp ? ts.group().strip() : "";
            String text = hasTimestamp ? body.substring(ts.end()).strip() : body.strip();
            turns.add(new NormalizedTranscript.Turn(i + 1, role, timestamp, text, raw));
        }
        List<String> metaWithUnclassified = new ArrayList<>(metaLines);
        metaWithUnclassified.addAll(unclassified);
        String agentText = String.join(" ", turns.stream()
                .filter(t -> t.role() == NormalizedTranscript.Role.AGENT)
                .map(NormalizedTranscript.Turn::text).toList());
        Map<String, String> facts = NormalizedTranscript.extractFacts(metaWithUnclassified, agentText);
        return new NormalizedTranscript(lines.length, turns, metaWithUnclassified, facts);
    }

    /** 文件头元信息：标题、括号包裹的客户/工号/来源/去重说明行。 */
    private static boolean isMeta(String line) {
        if (line.contains("客户回访语音文本")) return true;
        if (line.startsWith("（") || line.startsWith("(")) {
            return line.contains("客户") || line.contains("工号") || line.contains("来源")
                    || line.contains("重叠") || line.contains("投保日期") || line.contains("通话时长");
        }
        return false;
    }
}
