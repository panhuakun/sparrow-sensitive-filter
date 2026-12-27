package com.sparrow.sensitivefilter.core.internal;

import com.sparrow.sensitivefilter.core.RedactionStrategy;
import com.sparrow.sensitivefilter.core.SensitiveMatch;
import java.util.List;

/**
 * 统一替换引擎：所有检测器只产出区间，替换只在这里发生。
 *
 * <p>不允许每个检测器各自去改字符串 —— 那会导致替换顺序互相影响，
 * 症状是"同一个敏感值有时被替换两次、有时只替换一半"。
 */
public final class RedactionEngine {

    private RedactionEngine() {
    }

    /**
     * 按合并后的区间做替换。
     *
     * <p>从后向前替换：前面的替换会改变后面区间的下标，反过来才不会。
     *
     * @param content  原文
     * @param merged   合并后的区间
     * @param strategy 脱敏策略
     * @return 脱敏后的文本
     */
    public static String redact(String content, List<SensitiveMatch> merged, RedactionStrategy strategy) {
        if (merged.isEmpty()) {
            return content;
        }
        // 单次前向拼接，而不是从后向前反复 StringBuilder.replace：
        // 后者每次替换都要移动尾部字符，k 处命中就是 O(k·n)，命中上限 1000 时最坏要搬几千万字符。
        StringBuilder sb = new StringBuilder(content.length());
        int cursor = 0;
        for (SensitiveMatch match : merged) {
            sb.append(content, cursor, match.start());
            String replacement = strategy.apply(content.substring(match.start(), match.end()), match.type());
            sb.append(replacement == null ? "" : replacement);
            cursor = match.end();
        }
        sb.append(content, cursor, content.length());
        return sb.toString();
    }
}
