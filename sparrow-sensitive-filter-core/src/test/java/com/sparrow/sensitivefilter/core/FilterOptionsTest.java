package com.sparrow.sensitivefilter.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 过滤选项契约测试：默认值与非法值的响亮失败。
 */
class FilterOptionsTest {

    @Test
    @DisplayName("默认选项：三类检测全开、整段替换、标记放行、64K 上限")
    void defaultsAreExpected() {
        FilterOptions options = FilterOptions.defaults();

        assertThat(options.replacement()).isEqualTo("[REDACTED]");
        assertThat(options.enableField()).isTrue();
        assertThat(options.enablePattern()).isTrue();
        assertThat(options.enableContext()).isTrue();
        assertThat(options.maxLength()).isEqualTo(65536);
        assertThat(options.fallback()).isEqualTo(FallbackPolicy.MARK_AND_PASS);
    }

    @Test
    @DisplayName("非法替换串必须当场报错：空替换等于没脱敏")
    void blankReplacementIsRejected() {
        assertThatThrownBy(() -> new FilterOptions("  ", true, true, true, 100, FallbackPolicy.MARK_AND_PASS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("替换串");
    }

    @Test
    @DisplayName("非正数 maxLength 必须当场报错")
    void nonPositiveMaxLengthIsRejected() {
        assertThatThrownBy(() -> new FilterOptions("[REDACTED]", true, true, true, 0, FallbackPolicy.MARK_AND_PASS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxLength");
    }
}
