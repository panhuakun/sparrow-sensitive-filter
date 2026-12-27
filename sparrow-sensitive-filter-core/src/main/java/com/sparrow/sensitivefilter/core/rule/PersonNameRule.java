package com.sparrow.sensitivefilter.core.rule;

import com.sparrow.sensitivefilter.core.SensitiveMatch;
import com.sparrow.sensitivefilter.core.SensitiveRule;
import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.internal.NormalizedText;
import com.sparrow.sensitivefilter.core.internal.Separators;
import com.sparrow.sensitivefilter.core.internal.TextNormalizer;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 人名检测规则。
 *
 * <p>人名没有格式特征（手机号有位数、身份证有校验位），所以只在<b>有信号</b>时取值：
 * <ul>
 *   <li><b>词库里的中文提示词</b>（{@code 姓名：}、{@code 发件人：} 等，样本 type=PERSON_NAME）：
 *       只取分隔符后紧随的 2~4 个连续汉字，不吞掉引号、反引号、JSON 转义或后续文案；</li>
 *   <li><b>显示名形态</b>：{@code 张三<user@example.com>} 或邮箱已被前置流程替换后的
 *       {@code 张三<[REDACTED]>}，只替换尖括号前的汉字姓名。</li>
 * </ul>
 *
 * <p>刻意不做“任意 2~4 个汉字都像人名”的全量扫描：中文正文里满足该条件的普通词太多，
 * 没有信号时宁可漏杀也不大面积误杀。用户名键（{@code user_name} / {@code user.name} /
 * {@code Hai-user-name}）由字段规则按整个键值替换 —— 值无论是明文、URL 编码还是 Base64
 * 都一起替换，不需要解码，也不会把编码后的姓名残留下来。
 *
 * <p>取值长度固定为 2~4 个汉字：连续汉字超过 4 个时按“没取到有效值”处理，不截断脱敏
 * （只替换前 4 个会把“沈志豪是”这种相邻文案一起吞掉，还会留下结构残片）。
 */
public final class PersonNameRule implements SensitiveRule {

    /** 规则 ID。 */
    public static final String ID = "person-name";

    /** 中文姓名长度：常见复姓 + 双名最多 4 字，单字姓名不覆盖（噪音大）。 */
    private static final int MIN_NAME_LENGTH = 2;
    private static final int MAX_NAME_LENGTH = 4;

    /** 显示名 + 邮箱（或已被前置流程替换的 [REDACTED]）形态。 */
    private static final Pattern DISPLAY_NAME = Pattern.compile(
            "(?<![\\p{IsHan}])[\\p{IsHan}]{" + MIN_NAME_LENGTH + "," + MAX_NAME_LENGTH + "}"
                    + "(?=\\s*<\\s*(?:[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}"
                    + "|\\[REDACTED\\]|\\[redacted\\])\\s*>)");

    private final Pattern hintPattern;
    private final List<String> hints;

    public PersonNameRule(WordBank wordBank) {
        Set<String> allHints = new LinkedHashSet<>();
        addHints(allHints, wordBank.contextHints());
        addHints(allHints, wordBank.adjacentHints());
        this.hints = List.copyOf(allHints);
        this.hintPattern = hints.isEmpty() ? null : compileHints(hints);
    }

    private static void addHints(Set<String> target, Map<SensitiveType, Set<String>> hintsByType) {
        for (String hint : hintsByType.getOrDefault(SensitiveType.PERSON_NAME, Set.of())) {
            if (!hint.isEmpty()) {
                target.add(hint);
            }
        }
    }

    private static Pattern compileHints(List<String> hints) {
        StringBuilder regex = new StringBuilder("(?:");
        for (int i = 0; i < hints.size(); i++) {
            if (i > 0) {
                regex.append('|');
            }
            regex.append(Pattern.quote(hints.get(i)));
        }
        regex.append(')');
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public SensitiveType type() {
        return SensitiveType.PERSON_NAME;
    }

    @Override
    public List<SensitiveMatch> detect(String content) {
        if (content == null || content.isEmpty() || (hintPattern == null && content.indexOf('<') < 0)) {
            return List.of();
        }
        NormalizedText normalized = TextNormalizer.normalizeValue(content);
        String text = normalized.text();
        List<SensitiveMatch> matches = new ArrayList<>();
        if (hintPattern != null) {
            Matcher matcher = hintPattern.matcher(text);
            while (matcher.find()) {
                int[] span = nameAfterHint(text, matcher.end());
                if (span != null) {
                    addOriginal(matches, normalized, span[0], span[1]);
                }
            }
        }
        if (content.indexOf('<') >= 0) {
            Matcher matcher = DISPLAY_NAME.matcher(text);
            while (matcher.find()) {
                addOriginal(matches, normalized, matcher.start(), matcher.end());
            }
        }
        return matches;
    }

    private static void addOriginal(List<SensitiveMatch> matches, NormalizedText normalized,
                                    int normalizedStart, int normalizedEnd) {
        int[] original = normalized.toOriginalRange(normalizedStart, normalizedEnd);
        if (original[1] > original[0]) {
            matches.add(new SensitiveMatch(original[0], original[1], SensitiveType.PERSON_NAME, ID));
        }
    }

    /**
     * 从提示词结束处取紧随的汉字姓名。
     *
     * <p>支持词库提示词后的分隔符（{@code ： : = ＝ → >}）、带引号键值对
     * （{@code "姓名":"张三"}、{@code \"姓名\":\"张三\"}）以及反引号/引号包裹的值
     * （{@code 姓名：`张三`}）。姓名必须是 2~4 个连续汉字，遇到标点、空白、括号即停止；
     * 连续汉字超过 4 个视为没取到有效值（不截断）。
     *
     * @param text  归一化文本
     * @param index 提示词结束下标
     * @return 归一化坐标下的姓名区间；取不到返回 {@code null}
     */
    static int[] nameAfterHint(String text, int index) {
        int cursor = skipSpaces(text, index);
        cursor = skipClosingQuote(text, cursor);
        cursor = skipSpaces(text, cursor);
        if (cursor >= text.length() || !isNameSeparator(text.charAt(cursor))) {
            return null;
        }
        cursor = skipSpaces(text, cursor + 1);
        cursor = skipOpeningQuote(text, cursor);
        cursor = skipSpaces(text, cursor);
        int start = cursor;
        while (cursor < text.length() && isHan(text.charAt(cursor))) {
            cursor++;
        }
        int length = cursor - start;
        if (length < MIN_NAME_LENGTH || length > MAX_NAME_LENGTH) {
            return null;
        }
        return new int[]{start, cursor};
    }

    /**
     * 字段值里的汉字姓名区间（供字段规则在 PERSON_NAME 类型上复用同一口径）。
     *
     * <p>值以非汉字开头（如 {@code user_name=zhangsan}、{@code user_name=%E5%BC%A0...}）时返回
     * {@code null}，调用方按普通值整段替换；值以汉字开头（或引号/反引号包着汉字）时只取 2~4 个汉字。
     *
     * @param content 原文
     * @param start   值起点（含）
     * @param end     值终点（不含）
     * @return 原文坐标下的姓名区间；取不到返回 {@code null}
     */
    static int[] hanNameSpan(String content, int start, int end) {
        int cursor = skipSpaces(content, start, end);
        cursor = skipOpeningQuote(content, cursor, end);
        cursor = skipSpaces(content, cursor, end);
        int nameStart = cursor;
        while (cursor < end && isHan(content.charAt(cursor))) {
            cursor++;
        }
        int length = cursor - nameStart;
        if (length < MIN_NAME_LENGTH || length > MAX_NAME_LENGTH) {
            return null;
        }
        return new int[]{nameStart, cursor};
    }

    /**
     * 值是否以汉字或包裹符（引号/反引号/反斜杠转义引号）开头。
     *
     * <p>字段规则据此判断 PERSON_NAME 取值失败时能否退回通用 token 取值：以汉字/包裹符开头但没取到
     * 2~4 字姓名（如名字过长或已经是 {@code `[REDACTED]`}）必须放弃，否则二次过滤会把包裹符和
     * 后续结构一起替换掉；只有明文/URL 编码/Base64 这类 token 才按整段替换。
     *
     * @param content 原文
     * @param start   值起点
     * @param end     值终点
     * @return 是否汉字或包裹符开头
     */
    static boolean isHanOrWrappedStart(String content, int start, int end) {
        int cursor = skipSpaces(content, start, end);
        if (cursor >= end) {
            return false;
        }
        char c = content.charAt(cursor);
        if (isHan(c) || isQuoteChar(c) || isCjkOpeningQuote(c)) {
            return true;
        }
        return c == '\\' && cursor + 1 < end && isQuoteChar(content.charAt(cursor + 1));
    }

    private static int skipSpaces(String text, int from) {
        int cursor = from;
        while (cursor < text.length() && isNameSpace(text.charAt(cursor))) {
            cursor++;
        }
        return cursor;
    }

    private static int skipSpaces(String text, int from, int limit) {
        int cursor = from;
        while (cursor < limit && isNameSpace(text.charAt(cursor))) {
            cursor++;
        }
        return cursor;
    }

    private static boolean isNameSpace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || TextNormalizer.isSpaceLike(c);
    }

    private static boolean isNameSeparator(char c) {
        return Separators.isValueSeparator(c) || c == '>';
    }

    private static int skipClosingQuote(String text, int cursor) {
        if (cursor >= text.length()) {
            return cursor;
        }
        char c = text.charAt(cursor);
        if (c == '\\' && cursor + 1 < text.length() && isQuoteChar(text.charAt(cursor + 1))) {
            return cursor + 2;
        }
        return isQuoteChar(c) ? cursor + 1 : cursor;
    }

    private static int skipOpeningQuote(String text, int cursor) {
        return skipOpeningQuote(text, cursor, text.length());
    }

    private static int skipOpeningQuote(String text, int cursor, int limit) {
        if (cursor >= limit) {
            return cursor;
        }
        char c = text.charAt(cursor);
        if (c == '\\' && cursor + 1 < limit && isQuoteChar(text.charAt(cursor + 1))) {
            return cursor + 2;
        }
        return isQuoteChar(c) || isCjkOpeningQuote(c) ? cursor + 1 : cursor;
    }

    private static boolean isQuoteChar(char c) {
        return c == '"' || c == '\'' || c == '`';
    }

    private static boolean isCjkOpeningQuote(char c) {
        return c == '“' || c == '「' || c == '『';
    }

    private static boolean isHan(char c) {
        return Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN;
    }
}
