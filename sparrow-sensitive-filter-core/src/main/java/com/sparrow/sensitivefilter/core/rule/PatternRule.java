package com.sparrow.sensitivefilter.core.rule;

import com.sparrow.sensitivefilter.core.SensitiveMatch;
import com.sparrow.sensitivefilter.core.SensitiveRule;
import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.internal.PemBlocks;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 格式类检测：手机号、身份证、邮箱、银行卡、JWT、PEM 私钥。
 *
 * <p>每个类型都有<b>边界约束 + 合理性校验</b>：
 * <ul>
 *   <li>边界：前后不能再接数字，否则会把一串长数字里的片段当成手机号；</li>
 *   <li>校验：身份证校验位、银行卡 Luhn —— 没有校验位就会把订单号、流水号一起脱敏。</li>
 * </ul>
 *
 * <p>哪些类型启用由词库的 {@code disabled-patterns} 段决定（属人拥有资产）。
 *
 * <p><b>数字类合并为一次扫描</b>：手机号 / 身份证 / 银行卡原先各扫一遍正则，
 * 数字密集的日志上等于三趟全量扫描。现在按"数字连续段"一次遍历，再按段长分流：
 * 段边界天然满足"前后不接数字"，与正则的 lookbehind/lookahead 等价；
 * 身份证尾部的 {@code X/x} 单独处理。校验位与命中类型完全不变。
 */
public final class PatternRule implements SensitiveRule {

    /** 规则 ID。 */
    public static final String ID = "pattern";

    private static final Pattern EMAIL = Pattern.compile(
            "(?<![A-Za-z0-9._%+\\-])[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}(?![A-Za-z0-9.\\-])");
    private static final Pattern JWT = Pattern.compile(
            "eyJ[A-Za-z0-9_\\-]*\\.[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]*");

    /** 手机号：11 位，1 开头，第二位 3-9。 */
    private static final int PHONE_LENGTH = 11;
    /** 身份证：18 位（17 位数字 + 数字/X/x）。 */
    private static final int ID_CARD_LENGTH = 18;
    /** 银行卡：13-19 位（Luhn 校验）。 */
    private static final int BANK_CARD_MIN_LENGTH = 13;
    private static final int BANK_CARD_MAX_LENGTH = 19;

    private final List<Detector> textDetectors = new ArrayList<>();
    private final boolean phoneEnabled;
    private final boolean idCardEnabled;
    private final boolean bankCardEnabled;
    private final boolean privateKeyEnabled;

    public PatternRule(WordBank wordBank) {
        var enabled = wordBank.enabledPatterns();
        this.phoneEnabled = enabled.contains(SensitiveType.PHONE);
        this.idCardEnabled = enabled.contains(SensitiveType.ID_CARD);
        this.bankCardEnabled = enabled.contains(SensitiveType.BANK_CARD);
        this.privateKeyEnabled = enabled.contains(SensitiveType.PRIVATE_KEY);

        // 每个文本检测器先过一道字面量预筛：正则扫一遍 10KB 文本要几十微秒，
        // 而"这段文本里压根没有 @"这种判断只要一次 indexOf。
        // 预筛只做必要条件（有 @ 才可能有邮箱），不改变任何判定结果。
        if (enabled.contains(SensitiveType.EMAIL)) {
            textDetectors.add(new Detector(SensitiveType.EMAIL, EMAIL, text -> text.indexOf('@') >= 0));
        }
        if (enabled.contains(SensitiveType.JWT)) {
            // JWT 正则强制两段点号；只检查 "eyJ" 会让大量 eyJ、点号不足的文本
            // 在每个起点反复扫到结尾（O(n²)）。两个点号是必要条件，不是额外语义。
            textDetectors.add(new Detector(SensitiveType.JWT, JWT, PatternRule::hasTwoDots));
        }
        // PEM 私钥单独处理：它可能跨任意多行，而分块器必须知道"块在哪里"才能避免从中间切开。
        // 定位逻辑放在 PemBlocks，与分块器共用一份，避免两处判定漂移。
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public SensitiveType type() {
        return SensitiveType.CUSTOM;
    }

    @Override
    public List<SensitiveMatch> detect(String content) {
        List<SensitiveMatch> matches = new ArrayList<>();
        if (content == null || content.isEmpty()) {
            return matches;
        }
        for (Detector detector : textDetectors) {
            if (!detector.precondition().test(content)) {
                continue;
            }
            Matcher matcher = detector.pattern().matcher(content);
            while (matcher.find()) {
                matches.add(new SensitiveMatch(matcher.start(), matcher.end(), detector.type(), ID));
            }
        }
        if (privateKeyEnabled) {
            for (int[] range : PemBlocks.privateKeyRanges(content)) {
                matches.add(new SensitiveMatch(range[0], range[1], SensitiveType.PRIVATE_KEY, ID));
            }
        }
        if (phoneEnabled || idCardEnabled || bankCardEnabled) {
            scanDigitRuns(content, matches);
        }
        return matches;
    }

    /**
     * 一次遍历数字连续段，按段长分流到手机号 / 身份证 / 银行卡。
     *
     * <p>等价性要点：
     * <ul>
     *   <li>连续段就是整段数字，前后天然不是数字 —— 与 {@code (?<![0-9])…(?![0-9])} 等价；</li>
     *   <li>身份证要求整段 18 位，或 17 位数字紧跟 {@code X/x}；后者前后都不能再接 {@code X/x}/数字；</li>
     *   <li>银行卡取整段 13-19 位，不做子串匹配 —— 与正则的边界断言一致。</li>
     * </ul>
     *
     * @param content 原文
     * @param matches 命中收集器
     */
    private void scanDigitRuns(String content, List<SensitiveMatch> matches) {
        int index = 0;
        int length = content.length();
        while (index < length) {
            if (!isAsciiDigit(content.charAt(index))) {
                index++;
                continue;
            }
            int start = index;
            while (index < length && isAsciiDigit(content.charAt(index))) {
                index++;
            }
            int end = index;
            int digits = end - start;
            char before = start > 0 ? content.charAt(start - 1) : '\0';

            if (phoneEnabled && digits == PHONE_LENGTH
                    && content.charAt(start) == '1'
                    && content.charAt(start + 1) >= '3' && content.charAt(start + 1) <= '9') {
                matches.add(new SensitiveMatch(start, end, SensitiveType.PHONE, ID));
            }

            if (idCardEnabled) {
                // 全数字 18 位
                if (digits == ID_CARD_LENGTH && !isIdCardBoundary(before) && !isIdCardBoundary(charAt(content, end))
                        && PatternValidators.isValidIdCard(content, start, end)) {
                    matches.add(new SensitiveMatch(start, end, SensitiveType.ID_CARD, ID));
                }
                // 17 位数字 + X/x：尾字母也算身份证字符，前后的 X/x 同样要排除
                if (digits == ID_CARD_LENGTH - 1 && end < length && isIdCardSuffix(content.charAt(end))
                        && !isIdCardBoundary(before) && !isIdCardBoundary(charAt(content, end + 1))
                        && PatternValidators.isValidIdCard(content, start, end + 1)) {
                    matches.add(new SensitiveMatch(start, end + 1, SensitiveType.ID_CARD, ID));
                }
            }

            if (bankCardEnabled && digits >= BANK_CARD_MIN_LENGTH && digits <= BANK_CARD_MAX_LENGTH
                    && PatternValidators.passesLuhn(content, start, end)) {
                matches.add(new SensitiveMatch(start, end, SensitiveType.BANK_CARD, ID));
            }
        }
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isIdCardSuffix(char c) {
        return c == 'X' || c == 'x';
    }

    /** 身份证边界：数字与 X/x 都算同一个号码的一部分，不能从中间切。 */
    private static boolean isIdCardBoundary(char c) {
        return isAsciiDigit(c) || isIdCardSuffix(c);
    }

    private static char charAt(String content, int index) {
        return index >= 0 && index < content.length() ? content.charAt(index) : '\0';
    }

    /**
     * JWT 至少需要两个点号；这是正则的硬性前提，用来跳过不可能的文本。
     *
     * @param text 文本
     * @return 是否至少有两个点号
     */
    private static boolean hasTwoDots(String text) {
        int first = text.indexOf('.');
        return first >= 0 && text.indexOf('.', first + 1) >= 0;
    }

    /**
     * 文本类检测器。
     *
     * @param type         敏感类型
     * @param pattern      正则
     * @param precondition 字面量预筛：为 false 时直接跳过本类型（必须是必要条件，否则会漏杀）
     */
    private record Detector(SensitiveType type, Pattern pattern, Predicate<String> precondition) {
    }
}
