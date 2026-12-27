package com.sparrow.sensitivefilter.core.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PEM 私钥块的定位：格式检测与<b>分块边界保护</b>共用同一份实现。
 *
 * <p>PEM 私钥是唯一一个可以跨任意多行的敏感块。分块器如果从块中间切开，
 * 两个半块都不含 {@code -----END}，正则永远匹配不到 —— 症状是"分块后私钥不再脱敏"，
 * 且块越大越容易发生。所以块边界必须由分块器避开，而避开的前提是"哪里是块"只有一份判定。
 *
 * <p>能力刻意与 {@code PatternRule} 的判定保持一致：只认
 * {@code -----BEGIN ... PRIVATE KEY-----} 到对应 {@code -----END ... PRIVATE KEY-----}。
 */
public final class PemBlocks {

    /**
     * 私钥块。{@code [\s\S]*?} 是惰性字符类循环，不是重复组 —— 长文本上不会递归压栈。
     */
    private static final Pattern PRIVATE_KEY = Pattern.compile(
            "-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----");

    private PemBlocks() {
    }

    /**
     * 找出文本里所有私钥块。
     *
     * @param content 原文
     * @return 每个块的 {@code [start, end)}，按出现顺序
     */
    public static List<int[]> privateKeyRanges(String content) {
        // 两个必要条件缺一不可：只有 BEGIN 没有 END 时，惰性量词会从每个 BEGIN 一路扫到文末，
        // BEGIN 越多越接近 O(n²)；截断的日志里"BEGIN 有、END 没有"并不罕见。
        if (content == null || content.isEmpty()
                || content.indexOf("-----BEGIN") < 0 || content.indexOf("-----END") < 0) {
            return List.of();
        }
        Matcher matcher = PRIVATE_KEY.matcher(content);
        List<int[]> ranges = new ArrayList<>();
        while (matcher.find()) {
            ranges.add(new int[]{matcher.start(), matcher.end()});
        }
        return ranges;
    }
}
