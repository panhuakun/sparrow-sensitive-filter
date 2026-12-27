package com.sparrow.sensitivefilter.core.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.sparrow.sensitivefilter.core.SensitiveMatch;
import com.sparrow.sensitivefilter.core.SensitiveType;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 统一替换引擎：所有检测器只产出区间，替换只在这里发生。
 */
class RedactionEngineTest {

    @Test
    @DisplayName("没有命中时原样返回，不复制也不改动")
    void returnsInputWhenNoMatches() {
        assertThat(RedactionEngine.redact("原文", List.of(), (text, type) -> "[REDACTED]"))
                .isEqualTo("原文");
    }

    @Test
    @DisplayName("多段命中按区间替换，区间外的内容逐字保留")
    void replacesOnlyMatchedRanges() {
        String content = "a password=1 b token=2 c";
        List<SensitiveMatch> merged = List.of(
                new SensitiveMatch(11, 12, SensitiveType.PASSWORD, "field-name"),
                new SensitiveMatch(21, 22, SensitiveType.TOKEN, "field-name"));

        String result = RedactionEngine.redact(content, merged, (text, type) -> "[REDACTED]");

        assertThat(result).isEqualTo("a password=[REDACTED] b token=[REDACTED] c");
    }

    @Test
    @DisplayName("策略返回 null 时按空串处理：不把 null 拼进结果")
    void nullReplacementBecomesEmpty() {
        String content = "password=1";
        List<SensitiveMatch> merged = List.of(new SensitiveMatch(9, 10, SensitiveType.PASSWORD, "field-name"));

        assertThat(RedactionEngine.redact(content, merged, (text, type) -> null)).isEqualTo("password=");
    }

    @Test
    @DisplayName("替换串里的原文片段不会被再次替换：替换只按合并后的区间发生一次")
    void replacementHappensOnce() {
        String content = "password=secret";
        List<SensitiveMatch> merged = List.of(new SensitiveMatch(9, 15, SensitiveType.PASSWORD, "field-name"));

        assertThat(RedactionEngine.redact(content, merged, (text, type) -> text + text))
                .isEqualTo("password=secretsecret");
    }
}
