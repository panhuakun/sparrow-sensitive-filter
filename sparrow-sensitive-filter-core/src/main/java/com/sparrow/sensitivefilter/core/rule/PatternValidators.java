package com.sparrow.sensitivefilter.core.rule;

/**
 * 校验算法：只有格式特征、没有业务语义的号码类数据，靠校验位把误报压下去。
 *
 * <p>没有校验位时，"长度像手机号的数字"会把订单号、流水号一并脱敏 —— 那会让日志基本没法看。
 */
final class PatternValidators {

    private PatternValidators() {
    }

    /** 身份证 17 位数字的加权因子。 */
    private static final int[] ID_WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};

    /** 身份证校验位对照表。 */
    private static final char[] ID_CHECK_CODES = {'1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'};

    /**
     * 校验 18 位身份证（含校验位）。
     *
     * <p>按区间在原串上算，不取子串：数字密集的日志里每个数字连续段都要过一次校验，
     * 每段一次 {@code substring} 分配在订单号/流水号密集时很可观。
     *
     * @param text  原文
     * @param start 起始下标（含）
     * @param end   结束下标（不含）
     * @return 是否有效
     */
    static boolean isValidIdCard(String text, int start, int end) {
        if (text == null || end - start != 18) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            char c = text.charAt(start + i);
            if (c < '0' || c > '9') {
                return false;
            }
            sum += (c - '0') * ID_WEIGHTS[i];
        }
        char expected = ID_CHECK_CODES[sum % 11];
        char actual = Character.toUpperCase(text.charAt(start + 17));
        return expected == actual;
    }

    /**
     * Luhn 校验（银行卡）。
     *
     * @param text  原文
     * @param start 起始下标（含）
     * @param end   结束下标（不含）
     * @return 是否通过
     */
    static boolean passesLuhn(String text, int start, int end) {
        if (text == null || end - start < 2) {
            return false;
        }
        int sum = 0;
        boolean doubleDigit = false;
        for (int i = end - 1; i >= start; i--) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
            int digit = c - '0';
            if (doubleDigit) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            doubleDigit = !doubleDigit;
        }
        return sum % 10 == 0;
    }
}
