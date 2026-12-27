package com.sparrow.sensitivefilter.core.internal;

/**
 * 归一化后的文本 + 归一化下标到原文下标的映射。
 *
 * <p>归一化可能改变长度（删除零宽字符），因此命中区间必须能回映到原文，否则会出现
 * "脱敏位置错位" —— 比不脱敏更难发现，因为它看起来是脱敏过的。
 *
 * <p><b>恒等映射不建表</b>：绝大多数日志行既没有不可见字符、也没有全角字符，
 * 此时下标一一对应。每行都分配一份 {@code int[]} 再拷贝一次纯属浪费 ——
 * 邻近规则按行调用，长日志上这笔分配很可观。{@code originalOffsets == null} 即表示恒等映射。
 */
public final class NormalizedText {

    private final String text;
    private final int[] originalOffsets;

    /**
     * @param text            归一化后的文本
     * @param originalOffsets 第 i 个元素是 {@code text} 第 i 个字符在原文中的下标；
     *                        {@code null} 表示恒等映射（归一化没有改变长度）
     */
    private NormalizedText(String text, int[] originalOffsets) {
        if (text == null || (originalOffsets != null && text.length() != originalOffsets.length)) {
            throw new IllegalArgumentException("归一化文本与位置映射长度必须一致");
        }
        this.text = text;
        this.originalOffsets = originalOffsets == null ? null : originalOffsets.clone();
    }

    /**
     * 带显式位置映射的结果。
     *
     * @param text            归一化后的文本
     * @param originalOffsets 位置映射，长度必须与文本一致
     * @return 结果
     */
    public static NormalizedText of(String text, int[] originalOffsets) {
        return new NormalizedText(text, originalOffsets);
    }

    /**
     * 归一化前后长度一致的结果（恒等映射）。
     *
     * @param text 归一化后的文本
     * @return 结果
     */
    public static NormalizedText identity(String text) {
        return new NormalizedText(text, null);
    }

    /**
     * @return 归一化后的文本
     */
    public String text() {
        return text;
    }

    /**
     * 返回位置映射的副本。
     *
     * <p>恒等映射时按需生成 {@code [0, 1, 2, ...]}，调用方无法借此改到内部状态。
     *
     * @return 位置映射副本
     */
    public int[] originalOffsets() {
        if (originalOffsets == null) {
            int[] identity = new int[text.length()];
            for (int i = 0; i < identity.length; i++) {
                identity[i] = i;
            }
            return identity;
        }
        return originalOffsets.clone();
    }

    /**
     * 归一化下标对应的原文起始下标。
     *
     * @param normalizedIndex 归一化下标
     * @return 原文下标
     */
    public int originalStart(int normalizedIndex) {
        if (normalizedIndex < 0) {
            return 0;
        }
        if (originalOffsets == null) {
            return Math.min(normalizedIndex, text.length());
        }
        if (normalizedIndex >= originalOffsets.length) {
            return originalOffsets.length == 0 ? 0 : originalOffsets[originalOffsets.length - 1] + 1;
        }
        return originalOffsets[normalizedIndex];
    }

    /**
     * 归一化下标对应的原文结束下标（不含）。
     *
     * <p>结束下标取"下一个归一化字符的原文下标"，而不是"当前字符原文下标 + 1"——
     * 后者会在中间被删除过零宽字符时少覆盖那几个字符，导致残留。
     *
     * @param normalizedIndex 归一化下标
     * @return 原文下标（不含）
     */
    public int originalEnd(int normalizedIndex) {
        if (text.isEmpty() || normalizedIndex < 0) {
            return 0;
        }
        if (originalOffsets == null) {
            return Math.min(normalizedIndex + 1, text.length());
        }
        if (normalizedIndex + 1 < originalOffsets.length) {
            return originalOffsets[normalizedIndex + 1];
        }
        return originalOffsets[originalOffsets.length - 1] + 1;
    }

    /**
     * 把归一化区间 [start, end) 映射回原文区间。
     *
     * @param normalizedStart 归一化起始下标
     * @param normalizedEnd   归一化结束下标（不含）
     * @return 原文区间，长度为 2 的数组：[start, end)
     */
    public int[] toOriginalRange(int normalizedStart, int normalizedEnd) {
        return new int[]{originalStart(normalizedStart), originalEnd(Math.max(normalizedStart, normalizedEnd - 1))};
    }
}
