package com.sparrow.sensitivefilter.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.sparrow.sensitivefilter.core.internal.TextNormalizer;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 归一化契约：文本侧与词库侧共用同一套规则，否则"配好的词不命中"。
 */
class TextNormalizerTest {

    @Test
    @DisplayName("字段名规范化：去分隔符、全角转半角、小写")
    void normalizesFieldNames() {
        assertThat(TextNormalizer.normalizeFieldName("user_password")).isEqualTo("userpassword");
        assertThat(TextNormalizer.normalizeFieldName("User-Password")).isEqualTo("userpassword");
        assertThat(TextNormalizer.normalizeFieldName("ＰＡＳＳＷＯＲＤ")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeFieldName("pass\u200Bword")).isEqualTo("password");
    }

    @Test
    @DisplayName("切词：驼峰与分隔符都算边界，末位词决定语义")
    void tokenizesKeys() {
        assertThat(TextNormalizer.tokenize("user_password")).containsExactly("user", "password");
        assertThat(TextNormalizer.tokenize("userPassword")).containsExactly("user", "password");
        assertThat(TextNormalizer.tokenize("APIKey")).containsExactly("api", "key");
        assertThat(TextNormalizer.tokenize("passwordHash")).containsExactly("password", "hash");
        assertThat(TextNormalizer.tokenize("用户密码")).containsExactly("用户密码");
    }

    @Test
    @DisplayName("切词：中英文交界也是边界，否则日志里的 password=xxx 会被整段当成一个键名")
    void tokenizesAcrossHanLatinBoundary() {
        assertThat(TextNormalizer.tokenize("日志password")).containsExactly("日志", "password");
        assertThat(TextNormalizer.tokenize("调用接口accessToken")).containsExactly("调用接口", "access", "token");
        assertThat(TextNormalizer.tokenize("user密码")).containsExactly("user", "密码");
    }

    @Test
    @DisplayName("切词：数字不构成边界，abc123 不该被切开")
    void digitsAreNotBoundaries() {
        assertThat(TextNormalizer.tokenize("abc123")).containsExactly("abc123");
        assertThat(TextNormalizer.tokenize("order123id")).containsExactly("order123id");
    }

    @Test
    @DisplayName("值规范化：删除零宽字符后长度变短，但位置能回映原文")
    void normalizesValuesWithOffsetMapping() {
        var normalized = TextNormalizer.normalizeValue("pa\u200Bss");

        assertThat(normalized.text()).isEqualTo("pass");
        assertThat(normalized.originalStart(0)).isZero();
        // 第 4 个归一化字符对应原文下标 4（零宽字符占了下标 2）
        assertThat(normalized.originalStart(3)).isEqualTo(4);
        assertThat(normalized.originalEnd(3)).isEqualTo(5);
    }

    @Test
    @DisplayName("无需删除不可见字符时走恒等映射：位置仍是原文下标")
    void identityMappingKeepsOriginalOffsets() {
        var normalized = TextNormalizer.normalizeValue("abc");

        assertThat(normalized.text()).isEqualTo("abc");
        assertThat(normalized.originalStart(1)).isEqualTo(1);
        assertThat(normalized.originalEnd(2)).isEqualTo(3);
        assertThat(normalized.toOriginalRange(0, 3)).containsExactly(0, 3);
    }

    @Test
    @DisplayName("全角转半角不改变长度：恒等映射仍然成立")
    void foldedButSameLengthKeepsIdentityOffsets() {
        var normalized = TextNormalizer.normalizeValue("ＡＢ");

        assertThat(normalized.text()).isEqualTo("AB");
        assertThat(normalized.originalStart(1)).isEqualTo(1);
        assertThat(normalized.originalEnd(1)).isEqualTo(2);
    }

    @Test
    @DisplayName("位置映射访问器返回副本：调用方改数组不能污染归一化结果")
    void offsetAccessorIsDefensiveCopy() {
        var normalized = TextNormalizer.normalizeValue("ab");

        int[] offsets = normalized.originalOffsets();
        offsets[0] = 99;

        assertThat(normalized.originalStart(0)).isZero();
    }

    @Test
    @DisplayName("值规范化：零宽字符夹在中间时，命中区间必须覆盖被删掉的字符")
    void zeroWidthInsideValueIsCovered() {
        var normalized = TextNormalizer.normalizeValue("ab\u200Bcd");

        int[] range = normalized.toOriginalRange(0, normalized.text().length());
        assertThat(range[0]).isZero();
        assertThat(range[1]).isEqualTo(5);
    }

    @Test
    @DisplayName("比较用规范化：去零宽 + 全角转半角 + 小写")
    void normalizesForCompare() {
        assertThat(TextNormalizer.normalizeForCompare("ＰＡＳＳ")).isEqualTo("pass");
        assertThat(TextNormalizer.normalizeForCompare("pa\u200Bss")).isEqualTo("pass");
    }

    @Test
    @DisplayName("全角空格转半角空格：长度不变，位置映射不受影响")
    void foldsIdeographicSpace() {
        var normalized = TextNormalizer.normalizeValue("a\u3000b");

        assertThat(normalized.text()).isEqualTo("a b");
        assertThat(normalized.originalStart(2)).isEqualTo(2);
        assertThat(List.of(normalized.text())).containsExactly("a b");
    }

    @Test
    @DisplayName("不可见格式字符按 Unicode 类别判定：任何 Cf 字符都不能让键名绕过")
    void stripsEveryFormatCharNotJustKnownZeroWidth() {
        assertThat(TextNormalizer.normalizeFieldName("pass\u200Bword")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeFieldName("pass\u00ADword")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeFieldName("pass\u200Eword")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeFieldName("pass\uFE0Fword")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeFieldName("pass\u2061word")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeValue("abc\u00AD123").text()).isEqualTo("abc123");
        assertThat(TextNormalizer.normalizeForCompare("abc\uFE0F123")).isEqualTo("abc123");
    }

    @Test
    @DisplayName("与空格肉眼无异的字符按分隔符处理：否则键名里夹一个不换行空格就失配")
    void treatsSpaceLikeCharsAsSeparators() {
        assertThat(TextNormalizer.normalizeFieldName("pass\u00A0word")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeFieldName("pass\u3000word")).isEqualTo("password");
        assertThat(TextNormalizer.tokenize("pass\u00A0word")).containsExactly("pass", "word");
        assertThat(TextNormalizer.tokenize("pass\u3000word")).containsExactly("pass", "word");
    }

    @Test
    @DisplayName("空格类按 Unicode 类别判定：Zs/Zl/Zp 里任何一个夹进键名都不能让规则失效")
    void treatsEverySpaceSeparatorAsSeparator() {
        // 早期只收 U+00A0 与 U+3000，于是这两种各自都能让整条键名匹配失效
        assertThat(TextNormalizer.normalizeFieldName("pass\u2000word")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeFieldName("pass\u2003word")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeFieldName("pass\u2028word")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeFieldName("pass\u2029word")).isEqualTo("password");
        assertThat(TextNormalizer.tokenize("pass\u2000word")).containsExactly("pass", "word");
    }

    @Test
    @DisplayName("ASCII 空白不算空格类：它是分隔符本身，混进键名字符类会让回扫吞掉空格")
    void asciiWhitespaceIsNotSpaceLike() {
        assertThat(TextNormalizer.isSpaceLike(' ')).isFalse();
        assertThat(TextNormalizer.isSpaceLike('\t')).isFalse();
        assertThat(TextNormalizer.isSpaceLike('\n')).isFalse();
        assertThat(TextNormalizer.isSpaceLike('\u00A0')).isTrue();
        assertThat(TextNormalizer.isSpaceLike('\u2000')).isTrue();
        assertThat(TextNormalizer.isSpaceLike('\u2028')).isTrue();
    }

    @Test
    @DisplayName("组合标记（Mn）必须保留：一刀切会把手文/泰文的拼写切碎")
    void keepsCombiningMarks() {
        assertThat(TextNormalizer.normalizeFieldName("a\u0301b")).isEqualTo("a\u0301b");
    }

    @Test
    @DisplayName("U+034F 与 U+180E 同样不可见：删掉特判不会有测试变红，所以必须钉住")
    void stripsCombiningGraphemeJoinerAndMongolianVowelSeparator() {
        assertThat(TextNormalizer.normalizeFieldName("pass\u034Fword")).isEqualTo("password");
        assertThat(TextNormalizer.normalizeFieldName("pass\u180Eword")).isEqualTo("password");
    }
}
