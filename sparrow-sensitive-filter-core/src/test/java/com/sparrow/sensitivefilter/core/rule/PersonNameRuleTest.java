package com.sparrow.sensitivefilter.core.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.internal.RangeMerger;
import com.sparrow.sensitivefilter.core.internal.RedactionEngine;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 人名规则：提示词 + 2~4 个汉字、显示名、引号/转义形态与边界。
 */
class PersonNameRuleTest {

    private static final WordBank WORD_BANK = new WordBank(2,
            Map.of(SensitiveType.PERSON_NAME, Set.of("username")),
            Map.of(SensitiveType.PERSON_NAME, Set.of("姓名", "发件人", "收件人")),
            Map.of(SensitiveType.PERSON_NAME, Set.of("姓名", "发件人", "收件人")),
            Set.of(), Set.of(), Set.of(), false, Map.of(), Map.of());
    private static final PersonNameRule RULE = new PersonNameRule(WORD_BANK);

    static Stream<Arguments> cases() {
        return Stream.of(
                Arguments.of("姓名：张三", "姓名：[REDACTED]"),
                Arguments.of("姓名: 李四", "姓名: [REDACTED]"),
                Arguments.of("姓名＝王五", "姓名＝[REDACTED]"),
                Arguments.of("姓名：`王小明`", "姓名：`[REDACTED]`"),
                // JSON 字符串里的转义换行：只脱敏姓名，不吞反引号和后续 Markdown 标题
                Arguments.of("**当前用户信息**：姓名：`王小明`\\n\\n## File Storage Rules (MUST FOLLOW)",
                        "**当前用户信息**：姓名：`[REDACTED]`\\n\\n## File Storage Rules (MUST FOLLOW)"),
                Arguments.of("发件人：李四（附件 hcs.rar）", "发件人：[REDACTED]（附件 hcs.rar）"),
                Arguments.of("发件人：张三，收件人：李四", "发件人：[REDACTED]，收件人：[REDACTED]"),
                Arguments.of("\"发件人\":\"李四\"", "\"发件人\":\"[REDACTED]\""),
                Arguments.of("\\\"发件人\\\":\\\"李四\\\"", "\\\"发件人\\\":\\\"[REDACTED]\\\""),
                Arguments.of("\"姓名\"：王五", "\"姓名\"：[REDACTED]"),
                // 零宽字符夹在提示词里：归一化后仍命中，区间映射回原文只替换姓名
                Arguments.of("姓名\u200B：张三", "姓名\u200B：[REDACTED]"),
                // 显示名：邮箱未被前置替换 / 邮箱已被替换成 [REDACTED] 都命中
                Arguments.of("张三<user@example.com>", "[REDACTED]<user@example.com>"),
                Arguments.of("张三<[REDACTED]>", "[REDACTED]<[REDACTED]>"),
                // 长度边界：2~4 个汉字；超过 4 个不截断脱敏
                Arguments.of("姓名：张三丰", "姓名：[REDACTED]"),
                Arguments.of("姓名：欧阳娜娜", "姓名：[REDACTED]"),
                Arguments.of("姓名：欧阳娜娜娜", "姓名：欧阳娜娜娜"),
                Arguments.of("姓名：张", "姓名：张"),
                // 没有信号 / 非汉字 / 无分隔符：一律不命中
                Arguments.of("发件人：PowerMail", "发件人：PowerMail"),
                Arguments.of("发件人 PowerMail", "发件人 PowerMail"),
                Arguments.of("发件人：", "发件人："),
                Arguments.of("姓名：abc", "姓名：abc"),
                Arguments.of("姓名是张三", "姓名是张三"),
                Arguments.of("用户登录成功", "用户登录成功"),
                Arguments.of("a<b>c", "a<b>c"));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("cases")
    @DisplayName("人名判定：命中只替换姓名本身，未命中保持原文")
    void detectsAndRedacts(String input, String expected) {
        assertThat(redact(input)).isEqualTo(expected);
    }

    @Test
    @DisplayName("空输入与无提示词的词库：不报错、不命中")
    void emptyInputAndEmptyWordBank() {
        assertThat(RULE.detect(null)).isEmpty();
        assertThat(RULE.detect("")).isEmpty();

        PersonNameRule empty = new PersonNameRule(new WordBank(2,
                Map.of(), Map.of(), Map.of(), Set.of(), Set.of(), Set.of(), false, Map.of(), Map.of()));
        assertThat(empty.detect("姓名：张三")).isEmpty();
        assertThat(empty.detect("张三<user@example.com>")).hasSize(1);
    }

    @Test
    @DisplayName("人名提示词不由 ContextRule 处理：避免通用取值吞掉反引号/转义换行")
    void contextRuleSkipsPersonNameHints() {
        ContextRule context = new ContextRule(WORD_BANK);

        assertThat(context.detect("姓名：张三")).isEmpty();
        assertThat(context.reportSuspects("姓名：")).isEmpty();
        assertThat(context.detect("发件人：李四")).isEmpty();
    }

    private static String redact(String input) {
        List<com.sparrow.sensitivefilter.core.SensitiveMatch> merged =
                RangeMerger.merge(RULE.detect(input));
        return RedactionEngine.redact(input, merged, (text, type) -> "[REDACTED]");
    }
}
