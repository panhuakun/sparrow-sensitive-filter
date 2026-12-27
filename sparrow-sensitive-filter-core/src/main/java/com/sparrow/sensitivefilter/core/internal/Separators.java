package com.sparrow.sensitivefilter.core.internal;

/**
 * 在<b>原文</b>上判定的分隔符集合 —— 唯一出处。
 *
 * <p>为什么必须单点定义：归一化（{@link TextNormalizer}）只作用于键名与值，分隔符是在原文上判定的，
 * 于是每加一个归一化维度，都必须同时检查"原文上判定的字符集合"。字段规则、邻近规则、词库加载器
 * 各自写一份集合时，{@code →} 只进了其中两份，症状是 {@code 密码→abc} 脱敏而 {@code password→abc}
 * 明文残留 —— 两类日志长得几乎一样，却一个漏一个不漏。
 */
public final class Separators {

    /**
     * 键值分隔符（单字符）。全角写法必须与半角并列：它们在原文里不会被归一化。
     */
    public static final String VALUE_SEPARATORS = ":：=＝→";

    /**
     * 判定"这一行其实是另一个字段"时认的分隔符。
     *
     * <p>刻意不含 {@code →}：箭头后面跟的是值（{@code 密码→abc}），不是下一个键。
     */
    public static final String NEXT_KEY_SEPARATORS = "=:：＝";

    private Separators() {
    }

    /**
     * 是否为键值分隔符。
     *
     * @param c 字符
     * @return 是否分隔符
     */
    public static boolean isValueSeparator(char c) {
        return VALUE_SEPARATORS.indexOf(c) >= 0;
    }

    /**
     * 是否为"下一个键"的分隔符。
     *
     * @param c 字符
     * @return 是否分隔符
     */
    public static boolean isNextKeySeparator(char c) {
        return NEXT_KEY_SEPARATORS.indexOf(c) >= 0;
    }
}
