package com.bank.agent.governance.eval;

import java.util.regex.Pattern;

/** 评测样本脱敏：身份证号、银行卡号只保留首尾各 4 位。 */
final class EvalMask {

    private static final Pattern ID_CARD = Pattern.compile("(?<=\\D|^)\\d{17}[0-9Xx](?=\\D|$)");
    private static final Pattern BANK_CARD = Pattern.compile("(?<=\\D|^)\\d{16,19}(?=\\D|$)");

    private EvalMask() {}

    static String mask(String value) {
        if (value == null) {
            return null;
        }
        String masked = ID_CARD.matcher(value).replaceAll(m -> edges(m.group()));
        return BANK_CARD.matcher(masked).replaceAll(m -> edges(m.group()));
    }

    private static String edges(String s) {
        if (s.length() <= 8) {
            return "*".repeat(s.length());
        }
        return s.substring(0, 4) + "*".repeat(s.length() - 8) + s.substring(s.length() - 4);
    }
}
