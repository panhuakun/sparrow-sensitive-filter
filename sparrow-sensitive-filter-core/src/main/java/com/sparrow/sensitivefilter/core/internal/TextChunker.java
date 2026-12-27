package com.sparrow.sensitivefilter.core.internal;

import java.util.ArrayList;
import java.util.List;

/**
 * 长文本分块：把一次全量扫描拆成若干<b>带上下文重叠</b>的窗口。
 *
 * <p>分块只解决"单次扫描的文本太大"这一个问题，<b>不改变任何判定语义</b>：
 * <ul>
 *   <li>块边界只落在<b>行首</b>。引号值、键值对、Cookie 整行值都不跨行，
 *       从行中间切会把一个值切成两半 —— 前一半被当成完整值脱敏，后一半明文留在日志里。</li>
 *   <li>单行超过块大小时，<b>整行作为一个块</b>，不从中切。代价是这一块的扫描长度超过配置，
 *       但正确性优先；引号值/整行 Cookie 没有"最大长度"可用来选安全切点。</li>
 *   <li>跨行规则最多向后看 2 行（字段值最多跨 2 个换行、邻近规则最多看 2 行），
 *       所以每个块前后各带 {@value #CONTEXT_LINES} 行上下文；命中按<b>起始位置落在哪一块</b>
 *       归属，避免同一命中在相邻两块里各记一次。</li>
 *   <li>PEM 私钥块可以跨任意多行：凡是与块区间相交的窗口都扩展到整个私钥块，
 *       否则从块中间切开后两半都不含 {@code -----END}，私钥会整块漏掉。</li>
 * </ul>
 *
 * <p>窗口大小上界约为 {@code maxChunkSize + 4 行 + 相交的私钥块长度}；
 * 超大单行与超大私钥块会是例外，这是为正确性做的取舍。
 */
public final class TextChunker {

    /**
     * 块前后各带的行数。
     *
     * <p>必须与规则的最远跨行距离一致：{@code FieldRule} 的分隔符后最多 2 个换行，
     * {@code ContextRule} 最多向后看 2 行。改小会让恰好跨块的行对漏判。
     */
    static final int CONTEXT_LINES = 2;

    private TextChunker() {
    }

    /**
     * 一个扫描窗口。
     *
     * <p>{@code core} 是这一块"负责"的区间，命中按起始位置是否落在 core 归属；
     * {@code scan} 是实际送给规则检测的区间，向两侧各扩展了上下文行。
     *
     * @param coreStart 负责区间起点（含）
     * @param coreEnd   负责区间终点（不含）
     * @param scanStart 扫描区间起点（含）
     * @param scanEnd   扫描区间终点（不含）
     */
    public record Chunk(int coreStart, int coreEnd, int scanStart, int scanEnd) {
    }

    /**
     * 切分文本。
     *
     * @param content      原文
     * @param maxChunkSize 单块目标大小（字符数），必须为正
     * @return 按原文顺序排列、core 区间首尾相接且覆盖全文的窗口
     */
    public static List<Chunk> split(String content, int maxChunkSize) {
        if (content == null || content.isEmpty()) {
            return List.of();
        }
        if (maxChunkSize <= 0) {
            throw new IllegalArgumentException("分块大小必须为正数：" + maxChunkSize);
        }
        if (content.length() <= maxChunkSize) {
            // 常见路径：不切分、不复制字符串
            return List.of(new Chunk(0, content.length(), 0, content.length()));
        }

        List<int[]> protectedBlocks = lineAligned(PemBlocks.privateKeyRanges(content), content);
        List<Chunk> chunks = new ArrayList<>();
        int coreStart = 0;
        while (coreStart < content.length()) {
            int coreEnd = chooseCoreEnd(content, coreStart, maxChunkSize, protectedBlocks);
            int scanStart = retreatLines(content, coreStart, CONTEXT_LINES);
            int scanEnd = advanceLines(content, coreEnd, CONTEXT_LINES);
            for (int[] block : protectedBlocks) {
                if (block[0] < coreEnd && block[1] > coreStart) {
                    scanStart = Math.min(scanStart, block[0]);
                    scanEnd = Math.max(scanEnd, block[1]);
                }
            }
            chunks.add(new Chunk(coreStart, coreEnd, scanStart, scanEnd));
            coreStart = coreEnd;
        }
        return chunks;
    }

    /**
     * 选择本块负责区间的终点。
     *
     * <p>优先落在行首；一段内没有换行时整行作为一块；落在私钥块中间时退到块首
     * （块首已在当前块内则直接跨过整块）。
     *
     * @param content       原文
     * @param coreStart     本块起点（必为行首）
     * @param maxChunkSize  目标块大小
     * @param protectedBlocks 行对齐后的私钥块区间
     * @return 本块终点（不含），必大于 {@code coreStart}
     */
    private static int chooseCoreEnd(String content, int coreStart, int maxChunkSize,
                                     List<int[]> protectedBlocks) {
        int length = content.length();
        long target = (long) coreStart + maxChunkSize;
        if (target >= length) {
            return length;
        }
        int candidate = lineStartAtOrBefore(content, (int) target);
        if (candidate <= coreStart) {
            // 这一行本身就超过块大小：整行一块，绝不从行中间切。
            // 整行仍可能落在私钥块内（私钥的 BEGIN 行本身就可能比剩余额度长），下面统一调整。
            candidate = nextLineStart(content, coreStart);
        }
        boolean moved = true;
        while (moved) {
            moved = false;
            for (int[] block : protectedBlocks) {
                if (block[0] < candidate && candidate < block[1]) {
                    candidate = block[0] > coreStart ? block[0] : block[1];
                    moved = true;
                    break;
                }
            }
        }
        return candidate > coreStart ? candidate : nextLineStart(content, coreStart);
    }

    /**
     * 把私钥块区间扩展到整行，保证块边界始终是行首（不会出现行中间的边界）。
     *
     * @param ranges  原始区间
     * @param content 原文
     * @return 行对齐后的区间
     */
    private static List<int[]> lineAligned(List<int[]> ranges, String content) {
        if (ranges.isEmpty()) {
            return List.of();
        }
        List<int[]> aligned = new ArrayList<>(ranges.size());
        for (int[] range : ranges) {
            int start = lineStartAtOrBefore(content, range[0]);
            int end = range[1] >= content.length() ? content.length() : nextLineStart(content, range[1]);
            aligned.add(new int[]{start, end});
        }
        return aligned;
    }

    /**
     * 找出 {@code target} 位置所在行（或之前最近一行）的行首。
     *
     * @param content 原文
     * @param target  目标下标（可等于 {@code content.length()}）
     * @return 行首下标
     */
    private static int lineStartAtOrBefore(String content, int target) {
        int index = Math.min(target, content.length());
        while (index > 0 && content.charAt(index - 1) != '\n') {
            index--;
        }
        return index;
    }

    /**
     * 下一行的行首；没有下一行时返回文本长度。
     *
     * @param content 原文
     * @param from    行首下标
     * @return 下一行行首或文本长度
     */
    private static int nextLineStart(String content, int from) {
        int newline = content.indexOf('\n', from);
        return newline < 0 ? content.length() : newline + 1;
    }

    /**
     * 从行首向前回退若干行。
     *
     * @param content 原文
     * @param from    当前行首
     * @param lines   回退行数
     * @return 回退后的行首
     */
    private static int retreatLines(String content, int from, int lines) {
        int position = from;
        for (int i = 0; i < lines && position > 0; i++) {
            // from 是行首，position-1 是上一行行尾的换行；再往前找那一行的行首
            position = lineStartAtOrBefore(content, position - 1);
        }
        return position;
    }

    /**
     * 从行首向后前进若干行。
     *
     * @param content 原文
     * @param from    当前行首或文本终点
     * @param lines   前进行数
     * @return 前进后的位置
     */
    private static int advanceLines(String content, int from, int lines) {
        int position = from;
        for (int i = 0; i < lines && position < content.length(); i++) {
            position = nextLineStart(content, position);
        }
        return position;
    }
}
