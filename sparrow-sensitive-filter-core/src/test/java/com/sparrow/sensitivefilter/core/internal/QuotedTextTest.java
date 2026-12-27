package com.sparrow.sensitivefilter.core.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 引号片段扫描：字段规则与邻近规则共用这一份，口径不一致时同一个引号值会"一条正常、一条漏一半"。
 */
class QuotedTextTest {

    @Test
    @DisplayName("完整片段：内容区间不含两侧引号")
    void findsCompleteSegment() {
        QuotedText.Segment segment = QuotedText.segmentAt("say \"abc\" end", 4);

        assertThat(segment).isNotNull();
        assertThat(segment.quoteIndex()).isEqualTo(4);
        assertThat(segment.contentStart()).isEqualTo(5);
        assertThat(segment.contentEnd()).isEqualTo(8);
        assertThat(segment.isEmpty()).isFalse();
    }

    @Test
    @DisplayName("转义引号不闭合片段：\"a\\\"b\" 是一个值，不是两个")
    void escapedQuoteDoesNotClose() {
        QuotedText.Segment segment = QuotedText.segmentAt("\"a\\\"b\"", 0);

        assertThat(segment).isNotNull();
        assertThat(segment.contentEnd()).isEqualTo(5);
    }

    @Test
    @DisplayName("未闭合、跨行、越界一律返回 null：截断报文不能被当成完整片段")
    void unclosedOrCrossLineIsNull() {
        assertThat(QuotedText.segmentAt("\"abc", 0)).isNull();
        assertThat(QuotedText.segmentAt("\"a\nb\"", 0)).isNull();
        assertThat(QuotedText.segmentAt("abc", 0)).isNull();
        assertThat(QuotedText.segmentAt("abc", -1)).isNull();
        assertThat(QuotedText.segmentAt(null, 0)).isNull();
    }

    @Test
    @DisplayName("limit 之外的闭合引号不算闭合：保证片段不跨行")
    void closingQuoteBeyondLimitIsNotAccepted() {
        assertThat(QuotedText.segmentAt("\"abc\"", 0, 3)).isNull();
        assertThat(QuotedText.segmentAt("\"abc\"", 0, 5)).isNotNull();
    }

    @Test
    @DisplayName("空片段是「值为空」：isEmpty 为真，内容区间长度为 0")
    void emptySegment() {
        QuotedText.Segment segment = QuotedText.segmentAt("\"\"", 0);

        assertThat(segment).isNotNull();
        assertThat(segment.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("整行扫描：按出现顺序返回全部完整片段")
    void segmentsReturnsAllCompleteSegments() {
        String line = "say \"abc\" and 'd'";

        var segments = QuotedText.segments(line);

        assertThat(segments).hasSize(2);
        assertThat(segments.get(0).content(line)).isEqualTo("abc");
        assertThat(segments.get(1).content(line)).isEqualTo("d");
    }

    @Test
    @DisplayName("已知边界：撇号会被当成单引号起点，与后面最近的单引号配对")
    void apostrophePairsWithLaterSingleQuote() {
        // don't 里的撇号不是引号，但它与后面的 'd' 配对成一个片段，中间内容整体被跳过。
        // 这是单引号形态的固有歧义（英文缩写 vs 引号），属匹配语义，不在本类里自行改口径。
        String line = "don't say \"abc\" and 'd'";

        var segments = QuotedText.segments(line);

        assertThat(segments).hasSize(1);
        assertThat(segments.get(0).content(line)).contains("abc");
    }
}
