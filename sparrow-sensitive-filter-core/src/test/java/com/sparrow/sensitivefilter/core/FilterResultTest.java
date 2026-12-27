package com.sparrow.sensitivefilter.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 结果对象契约测试：只保留统计，不留任何可还原原文的字段。
 */
class FilterResultTest {

    @Test
    @DisplayName("未命中结果：原文原样返回且统计全空")
    void untouchedKeepsContent() {
        FilterResult result = FilterResult.untouched("服务启动成功");

        assertThat(result.content()).isEqualTo("服务启动成功");
        assertThat(result.filtered()).isFalse();
        assertThat(result.blocked()).isFalse();
        assertThat(result.matchCount()).isZero();
        assertThat(result.sensitiveTypes()).isEmpty();
        assertThat(result.ruleIds()).isEmpty();
        assertThat(result.suspects()).isEmpty();
    }

    @Test
    @DisplayName("集合字段保序：同一段文本的响应里类型/规则 ID 顺序不能随机")
    void collectionsPreserveIterationOrder() {
        java.util.LinkedHashSet<SensitiveType> types = new java.util.LinkedHashSet<>(
                List.of(SensitiveType.TOKEN, SensitiveType.PASSWORD));
        java.util.LinkedHashSet<String> ruleIds = new java.util.LinkedHashSet<>(List.of("b-rule", "a-rule"));

        FilterResult result = new FilterResult("x", true, false, 1, types, ruleIds, List.of());

        assertThat(result.sensitiveTypes()).containsExactly(SensitiveType.TOKEN, SensitiveType.PASSWORD);
        assertThat(result.ruleIds()).containsExactly("b-rule", "a-rule");
    }

    @Test
    @DisplayName("集合字段必须是不可变快照：调用方改不动内部状态")
    void collectionsAreImmutable() {
        List<String> suspects = new ArrayList<>(List.of("PASSWORD"));
        FilterResult result = new FilterResult("x", true, false, 1,
                java.util.Set.of(SensitiveType.PASSWORD), java.util.Set.of("rule-a"), suspects);

        assertThatThrownBy(() -> result.suspects().add("X"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.sensitiveTypes().add(SensitiveType.EMAIL))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
