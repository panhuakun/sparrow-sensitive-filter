package com.sparrow.sensitivefilter.core.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 归一化文本与位置映射：脱敏位置错位比不脱敏更难发现，因为它看起来是脱敏过的。
 */
class NormalizedTextTest {

    @Test
    @DisplayName("显式映射：起止下标都回映到原文，区间覆盖被删掉的字符")
    void mapsBackToOriginal() {
        // 原文 a?b?c（? 为被删除的不可见字符），归一化后 abc，下标 0/2/4
        NormalizedText text = NormalizedText.of("abc", new int[]{0, 2, 4});

        assertThat(text.originalStart(0)).isZero();
        assertThat(text.originalEnd(0)).isEqualTo(2);
        assertThat(text.originalStart(2)).isEqualTo(4);
        assertThat(text.originalEnd(2)).isEqualTo(5);
        assertThat(text.toOriginalRange(0, 3)).containsExactly(0, 5);
    }

    @Test
    @DisplayName("恒等映射：按需生成下标，不建表")
    void identityMapping() {
        NormalizedText text = NormalizedText.identity("abc");

        assertThat(text.originalOffsets()).containsExactly(0, 1, 2);
        assertThat(text.originalStart(1)).isEqualTo(1);
        assertThat(text.originalEnd(1)).isEqualTo(2);
    }

    @Test
    @DisplayName("越界与空文本不抛异常：归一化下标超界时退回边界值")
    void outOfRangeIsClamped() {
        NormalizedText text = NormalizedText.identity("abc");

        assertThat(text.originalStart(-1)).isZero();
        assertThat(text.originalStart(99)).isEqualTo(3);
        assertThat(text.originalEnd(-1)).isZero();

        NormalizedText empty = NormalizedText.identity("");
        assertThat(empty.originalEnd(0)).isZero();
        assertThat(empty.originalStart(0)).isZero();
    }

    @Test
    @DisplayName("映射长度与文本长度不一致必须抛错：静默错位会让脱敏落在错误位置")
    void mismatchedMappingFails() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> NormalizedText.of("abc", new int[]{0, 1}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("位置映射返回副本：调用方改数组不能污染内部状态")
    void offsetsAreDefensiveCopies() {
        NormalizedText text = NormalizedText.of("ab", new int[]{0, 3});

        int[] offsets = text.originalOffsets();
        offsets[0] = 99;

        assertThat(text.originalStart(0)).isZero();
    }
}
