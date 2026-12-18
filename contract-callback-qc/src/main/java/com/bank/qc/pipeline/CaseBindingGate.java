package com.bank.qc.pipeline;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * L2 案例绑定 + 数据质量门禁（阻断性前置，fail-closed）。
 *
 * <p>规则：关键字段「可观测且不一致」→ 拒绝判定；「可观测字段过少」→ 证据不足拒绝判定；
 * 脱敏/占位值进白名单不参与校验；口径冲突登记为人工确认，不自动判违规。
 * 绝不允许用另一张单的保单数据去校验当前录音。</p>
 */
@Component
public class CaseBindingGate {

    /** 参与绑定的关键字段及事实字段名映射。 */
    private static final Map<String, String> KEY_TO_FACT = new LinkedHashMap<>();
    static {
        KEY_TO_FACT.put("customerMarker", "customerMarker");
        KEY_TO_FACT.put("applicationDate", "applicationDate");
        KEY_TO_FACT.put("productName", "productName");
        KEY_TO_FACT.put("agentNo", "agentNo");
        KEY_TO_FACT.put("salesChannel", "salesChannel");
        KEY_TO_FACT.put("serviceHotline", "serviceHotline");
        KEY_TO_FACT.put("insuredName", "insuredName");
        KEY_TO_FACT.put("agentName", "agentName");
        KEY_TO_FACT.put("idTail", "idTail");
        KEY_TO_FACT.put("receiptDate", "receiptDate");
    }
    /** 归一化的事实字段：录音文案与系统数据写法可能不同。 */
    private static final Set<String> DATE_KEYS = Set.of("applicationDate", "receiptDate");

    public BindingResult check(NormalizedTranscript transcript, CaseBundle bundle) {
        List<String> mismatches = new ArrayList<>();
        List<String> matched = new ArrayList<>();
        List<String> unobservable = new ArrayList<>();
        List<String> whitelisted = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        Map<String, String> facts = transcript.getFacts();

        for (Map.Entry<String, String> e : KEY_TO_FACT.entrySet()) {
            String key = e.getKey();
            String expected = bundle.bindingKeys.get(key);
            if (expected == null || expected.isBlank()) continue;
            if (isWhitelisted(expected, bundle)) {
                whitelisted.add(key + "=" + expected);
                continue;
            }
            String observed = facts.get(e.getValue());
            if (observed == null || observed.isBlank() || isWhitelisted(observed, bundle)) {
                unobservable.add(key);
                continue;
            }
            if (equivalent(key, expected, observed)) matched.add(key + "=" + observed);
            else mismatches.add(key + ": 系统=" + expected + " / 录音=" + observed);
        }
        for (CaseBundle.QualityConflict c : bundle.qualityConflicts) {
            if ("MANUAL_CONFIRM".equals(c.resolution)) {
                conflicts.add(c.id + " " + c.field + "：" + c.note);
            }
        }

        String decision;
        String reason;
        if (!mismatches.isEmpty()) {
            decision = BindingResult.CASE_MISMATCH;
            reason = "案例绑定失败（fail-closed）：" + mismatches.size() + " 个关键字段不一致，拒绝跨单比对";
        } else if (matched.size() < 2) {
            decision = BindingResult.INSUFFICIENT_EVIDENCE;
            reason = "案例绑定证据不足：仅 " + matched.size() + " 个关键字段可观测，拒绝判定";
        } else {
            decision = BindingResult.ACCEPT;
            reason = "案例绑定通过：" + matched.size() + " 个关键字段一致，"
                    + unobservable.size() + " 项不可观测，" + conflicts.size() + " 项口径冲突转人工确认";
        }
        return new BindingResult(BindingResult.ACCEPT.equals(decision), decision,
                bundle.caseId, bundle.fingerprint(), mismatches, matched, unobservable,
                whitelisted, conflicts, reason);
    }

    private static boolean isWhitelisted(String value, CaseBundle bundle) {
        if (value == null) return true;
        return bundle.maskWhitelist.stream().anyMatch(value::contains);
    }

    private static boolean equivalent(String key, String expected, String observed) {
        String a = expected.toLowerCase(Locale.ROOT).replaceAll("\\s", "");
        String b = observed.toLowerCase(Locale.ROOT).replaceAll("\\s", "");
        if (DATE_KEYS.contains(key)) {
            a = normalizeDate(a);
            b = normalizeDate(b);
        }
        return a.equals(b) || a.contains(b) || b.contains(a);
    }

    /** 2026年10月31日 / 2026-10-31 → 2026-10-31。 */
    private static String normalizeDate(String s) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d{4})年(\\d{1,2})月(\\d{1,2})日").matcher(s);
        if (m.find()) {
            return m.group(1) + "-" + String.format("%02d", Integer.parseInt(m.group(2)))
                    + "-" + String.format("%02d", Integer.parseInt(m.group(3)));
        }
        return s;
    }
}
