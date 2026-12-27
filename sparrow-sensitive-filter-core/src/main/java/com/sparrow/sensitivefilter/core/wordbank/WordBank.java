package com.sparrow.sensitivefilter.core.wordbank;

import com.sparrow.sensitivefilter.core.SensitiveType;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 词库。
 *
 * <p>词条内容属于<b>人拥有资产</b>：它同时是运行时数据源和判卷输入，
 * AI 擅自加词等于改测试数据。增删词条走 contract-change 流程。
 *
 * <p>本对象里的所有词条都已经是<b>规范化</b>后的形态：加载时统一用
 * {@link com.sparrow.sensitivefilter.core.internal.TextNormalizer} 处理，
 * 文本侧比对时也调同一个函数 —— 两边规则不同就会漂移。
 *
 * <p>数据来源只有一份：使用方在 yml 里写“示例文本 + 敏感片段”，由
 * {@link WordBankLoader} 展开成这里的字段名、提示词与紧邻提示词。运行期规则不再认识 yml。
 *
 * @param version              词库版本；判卷 golden 必须绑定同一版本
 * @param fields               敏感字段名 → 类型
 * @param contextHints         邻近判定提示词 → 类型（提示词后必须有分隔符）
 * @param adjacentHints        紧邻判定提示词 → 类型（提示词后直接跟值，无分隔符）
 * @param exemptFieldNames     豁免字段名（优先于一切敏感判定）
 * @param exemptValues         豁免值（已打码的值不再二次脱敏）
 * @param enabledPatterns      启用的格式类检测
 * @param parseJsonStringValues 是否逐层反转义后再扫描（转义嵌套只脱最内层；不要求输入是合法 JSON）
 * @param valueLimits          字段/邻近取值的最大长度（按规范化词条索引；缺省不限制）
 * @param adjacentValueLimits  紧邻取值的最大长度（按规范化提示词索引）
 */
public record WordBank(
        int version,
        Map<SensitiveType, Set<String>> fields,
        Map<SensitiveType, Set<String>> contextHints,
        Map<SensitiveType, Set<String>> adjacentHints,
        Set<String> exemptFieldNames,
        Set<String> exemptValues,
        Set<SensitiveType> enabledPatterns,
        boolean parseJsonStringValues,
        Map<String, Integer> valueLimits,
        Map<String, Integer> adjacentValueLimits) {

    public WordBank {
        fields = immutable(fields);
        contextHints = immutable(contextHints);
        adjacentHints = immutable(adjacentHints);
        exemptFieldNames = ordered(exemptFieldNames);
        exemptValues = ordered(exemptValues);
        enabledPatterns = ordered(enabledPatterns);
        valueLimits = immutableLimits(valueLimits);
        adjacentValueLimits = immutableLimits(adjacentValueLimits);
    }

    private static <T> Set<T> ordered(Set<T> source) {
        return source == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(source));
    }

    /**
     * 取全部敏感字段名（跨类型扁平）。
     *
     * @return 字段名集合
     */
    public Set<String> allFieldNames() {
        Set<String> all = new LinkedHashSet<>();
        fields.values().forEach(all::addAll);
        return Collections.unmodifiableSet(all);
    }

    /**
     * 判断字段名是否被豁免。
     *
     * @param normalizedFieldName 已规范化的字段名
     * @return 是否豁免
     */
    public boolean isExemptFieldName(String normalizedFieldName) {
        return exemptFieldNames.contains(normalizedFieldName);
    }

    /**
     * 判断值是否被豁免。
     *
     * @param value 原始值
     * @return 是否豁免
     */
    public boolean isExemptValue(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        return exemptValues.contains(
                com.sparrow.sensitivefilter.core.internal.TextNormalizer.normalizeForCompare(value.trim()));
    }

    /**
     * 转成不可变视图，<b>保留插入顺序</b>。
     *
     * <p>不用 {@code Set.copyOf}：它用随机盐打乱迭代起点，同一份词库每次启动的词条顺序都不同 ——
     * 启动自检日志因此不可复现（同机数字对比失真），中文后缀匹配在同优先级词条间的取舍也失去确定性。
     *
     * @param source 原始映射
     * @return 不可变映射
     */
    private static Map<SensitiveType, Set<String>> immutable(Map<SensitiveType, Set<String>> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<SensitiveType, Set<String>> copy = new LinkedHashMap<>();
        source.forEach((type, names) ->
                copy.put(type, Collections.unmodifiableSet(new LinkedHashSet<>(names))));
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Integer> immutableLimits(Map<String, Integer> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> copy = new LinkedHashMap<>(source);
        copy.forEach((name, limit) -> {
            if (name == null || name.isEmpty() || limit == null || limit <= 0) {
                throw new IllegalArgumentException("取值长度上限非法：" + name + "=" + limit);
            }
        });
        return Collections.unmodifiableMap(copy);
    }

    /**
     * 便捷入口：不带紧邻提示词与长度上限。
     *
     * @param version          版本
     * @param fields           字段名
     * @param contextHints     邻近提示词
     * @param exemptFieldNames 豁免字段名
     * @param exemptValues     豁免值
     * @param enabledPatterns  格式类开关
     * @return 词库
     */
    public static WordBank of(int version,
                              Map<SensitiveType, Set<String>> fields,
                              Map<SensitiveType, Set<String>> contextHints,
                              Set<String> exemptFieldNames,
                              Set<String> exemptValues,
                              Set<SensitiveType> enabledPatterns) {
        return new WordBank(version, fields, contextHints, Map.of(), exemptFieldNames, exemptValues,
                enabledPatterns, false, Map.of(), Map.of());
    }
}
