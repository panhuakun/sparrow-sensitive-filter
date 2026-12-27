package com.sparrow.sensitivefilter.core.internal;

import java.util.ArrayList;
import java.util.List;

/**
 * 引号片段扫描的<b>唯一实现</b>。
 *
 * <p>邻近规则有两条取引号值的路径（提示词后同行取值、引号片段形态），早期各写一份：
 * 一条用 {@code indexOf} 找闭合引号、一条用正则 {@code "[^"]*"}。两者都不认转义，
 * 于是 {@code 密码："a\"b"} 与 {@code value="a\"b"} 都会在 {@code \"} 的引号处截断 ——
 * 输出成 {@code 密码："[REDACTED]"b"}：看着脱敏了，值却漏了一半。
 *
 * <p>口径与字段规则的引号值正则 {@code "(?:[^"\\\r\n]|\\.)*"} 对齐：
 * 反斜杠后的字符不参与闭合判定，遇到换行视为未闭合。两处规则不同就会漂移，
 * 症状是"同一个引号值在字段规则里正常、在邻近规则里漏一半"。
 */
public final class QuotedText {

    private QuotedText() {
    }

    /**
     * 一个完整的引号片段。
     *
     * @param quoteIndex   起始引号在原文中的下标
     * @param contentStart 内容起始下标（含）
     * @param contentEnd   内容结束下标（不含），即闭合引号的下标
     */
    public record Segment(int quoteIndex, int contentStart, int contentEnd) {

        /**
         * @return 片段内容
         */
        public String content(String source) {
            return source.substring(contentStart, contentEnd);
        }

        /**
         * @return 内容是否为空（{@code ""}）
         */
        public boolean isEmpty() {
            return contentStart >= contentEnd;
        }
    }

    /**
     * 扫描一行里全部完整的引号片段。
     *
     * <p>未闭合的引号按普通字符处理并继续向后扫：整行里它可能只是撇号（{@code don't}），
     * 不应因此漏掉后面真正闭合的片段。
     *
     * @param line 一行原文
     * @return 片段列表，按出现顺序
     */
    public static List<Segment> segments(String line) {
        List<Segment> result = new ArrayList<>();
        if (line == null || line.isEmpty()) {
            return result;
        }
        int index = 0;
        while (index < line.length()) {
            char c = line.charAt(index);
            if (c != '"' && c != '\'') {
                index++;
                continue;
            }
            Segment segment = segmentAt(line, index);
            if (segment == null) {
                index++;
                continue;
            }
            result.add(segment);
            index = segment.contentEnd() + 1;
        }
        return result;
    }

    /**
     * 若 {@code start} 处是引号，返回从它开始的完整片段。
     *
     * @param line  一行原文
     * @param start 起始下标
     * @return 片段；该位置不是引号或引号未闭合时返回 {@code null}
     */
    public static Segment segmentAt(String line, int start) {
        return segmentAt(line, start, line == null ? 0 : line.length());
    }

    /**
     * 若 {@code start} 处是引号，返回从它开始的完整片段，且闭合引号必须落在 {@code limit} 内。
     *
     * @param text  原文
     * @param start 起始下标
     * @param limit 扫描上限（不含）
     * @return 片段；该位置不是引号、引号未闭合或闭合位置越界时返回 {@code null}
     */
    public static Segment segmentAt(String text, int start, int limit) {
        int end = Math.min(limit, text == null ? 0 : text.length());
        if (text == null || start < 0 || start >= end) {
            return null;
        }
        char quote = text.charAt(start);
        if (quote != '"' && quote != '\'') {
            return null;
        }
        int index = start + 1;
        while (index < end) {
            char c = text.charAt(index);
            if (c == '\\') {
                // 转义：跳过被转义的字符，\" 不再闭合片段
                index += 2;
                continue;
            }
            if (c == quote) {
                return new Segment(start, start + 1, index);
            }
            if (c == '\r' || c == '\n') {
                return null;
            }
            index++;
        }
        return null;
    }
}
