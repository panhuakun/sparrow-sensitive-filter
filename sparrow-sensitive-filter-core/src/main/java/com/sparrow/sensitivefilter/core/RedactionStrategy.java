package com.sparrow.sensitivefilter.core;

/**
 * 脱敏策略：把命中的原文变成可输出的文本。
 *
 * <p>默认实现是整段替换（最安全）；按类型做部分掩码（手机号保留前 3 后 4）是可选增强，
 * 需业务显式启用 —— 部分掩码会保留原文结构信息，是否可接受由使用方决定，不由内核默认。
 */
@FunctionalInterface
public interface RedactionStrategy {

    /**
     * 对命中文本做脱敏。
     *
     * @param matchedText 命中的原文片段
     * @param type        命中类型
     * @return 脱敏后的文本；不得返回原文
     */
    String apply(String matchedText, SensitiveType type);
}
