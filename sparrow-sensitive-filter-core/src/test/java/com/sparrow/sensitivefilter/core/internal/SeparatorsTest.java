package com.sparrow.sensitivefilter.core.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 原文上判定的分隔符集合：三处（字段规则 / 邻近规则 / 词库加载器）共用同一份。
 *
 * <p>各写一份时 {@code →} 只进了其中两份，症状是 {@code 密码→abc} 脱敏而 {@code password→abc} 明文残留。
 */
class SeparatorsTest {

    @Test
    @DisplayName("键值分隔符：半角与全角并列，且含箭头")
    void valueSeparatorsCoverHalfAndFullWidth() {
        for (char c : new char[]{':', '：', '=', '＝', '→'}) {
            assertThat(Separators.isValueSeparator(c)).as("分隔符 %s", c).isTrue();
        }
        assertThat(Separators.isValueSeparator('-')).isFalse();
        assertThat(Separators.isValueSeparator('>')).isFalse();
    }

    @Test
    @DisplayName("「下一个键」的分隔符不含箭头：箭头后面跟的是值，不是键")
    void nextKeySeparatorsExcludeArrow() {
        for (char c : new char[]{':', '：', '=', '＝'}) {
            assertThat(Separators.isNextKeySeparator(c)).as("分隔符 %s", c).isTrue();
        }
        assertThat(Separators.isNextKeySeparator('→')).isFalse();
    }
}
