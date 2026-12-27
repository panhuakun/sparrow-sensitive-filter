package com.sparrow.sensitivefilter.core;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 过滤结果。
 *
 * <p>刻意<b>不包含</b>原始敏感值、命中片段或任何可逆映射：结果对象会被日志、监控、导出附件
 * 到处传，一个"能还原原文"的字段就是新的泄漏面。统计只保留类型、规则 ID 与数量。
 *
 * @param content         脱敏后的文本（BLOCK_RECORD 兜底时为整条屏蔽后的内容）
 * @param filtered        是否发生了替换
 * @param blocked         是否整条记录被屏蔽
 * @param matchCount      合并后的命中区间数（不是各检测器命中数之和）
 * @param sensitiveTypes  命中的敏感类型集合
 * @param ruleIds         命中的规则 ID 集合
 * @param suspects        疑似存在但未能定位值的提示词类型（不含任何原文片段）
 */
public record FilterResult(
        String content,
        boolean filtered,
        boolean blocked,
        int matchCount,
        Set<SensitiveType> sensitiveTypes,
        Set<String> ruleIds,
        List<String> suspects) {

    public FilterResult {
        // 用 LinkedHashSet 而不是 Set.copyOf：后者不保证迭代顺序，
        // 同一段文本的 HTTP 响应里类型/规则 ID 数组顺序会随机变化，比对与截图都没法稳定复现。
        sensitiveTypes = sensitiveTypes == null
                ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(sensitiveTypes));
        ruleIds = ruleIds == null
                ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(ruleIds));
        suspects = suspects == null ? List.of() : List.copyOf(suspects);
    }

    /**
     * 空结果：没有命中时使用。
     *
     * @param content 原文（无命中即原样返回）
     * @return 空结果
     */
    public static FilterResult untouched(String content) {
        return new FilterResult(content, false, false, 0, Set.of(), Set.of(), List.of());
    }
}
