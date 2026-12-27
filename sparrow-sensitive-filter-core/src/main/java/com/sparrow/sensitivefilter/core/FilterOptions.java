package com.sparrow.sensitivefilter.core;

/**
 * 单次过滤的行为开关。
 *
 * <p>用不可变 record 而不是可变 Builder 对象：过滤选项会被并发调用共享，一旦允许中途改写，
 * 同一批日志里就可能出现"前半段按旧配置、后半段按新配置"的输出，事后无法复现。
 *
 * <p><b>没有 JSON 开关</b>：JSON 里的 {@code "key":"value"} 与普通键值对是同一个结构，
 * 由字段规则统一判定。早期版本留过一个 {@code enableJson}，但它没有任何实现 ——
 * 关掉也不影响结果（配置了等于没配），这种开关比没有开关更糟，已删除。
 *
 * @param replacement   兜底替换串，命中后用它替换敏感原文
 * @param enableField   是否启用敏感字段名 / 键值对检测（含 JSON 形态）
 * @param enablePattern 是否启用格式类检测（手机号、身份证、JWT 等）
 * @param enableContext 是否启用邻近（提示词 + 邻近值）与人名规则检测
 * @param maxLength     分块大小（单次扫描的最大字符数）；超过它的输入会在行首自动分块，不再拒绝
 * @param fallback      识别不确定时的兜底策略
 */
public record FilterOptions(
        String replacement,
        boolean enableField,
        boolean enablePattern,
        boolean enableContext,
        int maxLength,
        FallbackPolicy fallback) {

    /** 默认替换串。 */
    public static final String DEFAULT_REPLACEMENT = "[REDACTED]";

    /**
     * 默认分块大小：64K 字符。
     *
     * <p>它不再是"输入上限"—— 超过它的输入会在行首自动分块，不会被拒绝。
     * {@code evals/budgets.json} 的 {@code maxInputLength} 与这个值对齐，改一处必须改两处。
     */
    public static final int DEFAULT_MAX_LENGTH = 65536;

    /**
     * 单条记录合并后的命中区间上限。
     *
     * <p>与 {@code evals/budgets.json} 的 {@code maxMatchesPerRecord} 对齐：超出视为执行异常，
     * 不截断输出。截断会把一段可能仍含敏感内容的数据原样导出，比报错更危险。
     */
    public static final int DEFAULT_MAX_MATCHES = 1000;

    public FilterOptions {
        if (replacement == null || replacement.isBlank()) {
            throw new IllegalArgumentException("替换串不能为空：空替换等于把敏感内容原样留着");
        }
        if (maxLength <= 0) {
            throw new IllegalArgumentException("maxLength 必须为正数：非正数无法分块，任何输入都会立刻失败");
        }
        if (fallback == null) {
            throw new IllegalArgumentException("兜底策略不能为空");
        }
    }

    /**
     * 默认选项：三类检测全开，整段替换，标记放行。
     *
     * @return 默认选项
     */
    public static FilterOptions defaults() {
        return new FilterOptions(
                DEFAULT_REPLACEMENT,
                true,
                true,
                true,
                DEFAULT_MAX_LENGTH,
                FallbackPolicy.MARK_AND_PASS);
    }
}
