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
 * 邻近（上下文）判定：提示词 + 邻近值，以及定位不到时的疑似标记。
 */
class ContextRuleTest {

    private static final ContextRule RULE = new ContextRule(wordBank());
    private static final ContextRule ADJACENT_RULE = new ContextRule(adjacentWordBank());

    static WordBank wordBank() {
        // 字段名也要放进词库：引号片段形态依赖"敏感字段名出现在引号里"这个信号
        return WordBank.of(2,
                Map.of(SensitiveType.PASSWORD, Set.of("password", "passwd", "pwd")),
                Map.of(SensitiveType.PASSWORD, Set.of("密码")),
                Set.of(), Set.of(), Set.of());
    }

    static WordBank adjacentWordBank() {
        return new WordBank(2,
                Map.of(),
                Map.of(),
                Map.of(SensitiveType.PASSWORD, Set.of("密码")),
                Set.of(), Set.of(), Set.of(),
                false,
                Map.of(),
                Map.of("密码", 3));
    }

    static Stream<Arguments> cases() {
        return Stream.of(
                // 同行取值
                Arguments.of("密码：123456", "密码：[REDACTED]"),
                Arguments.of("密码: 123456", "密码: [REDACTED]"),
                Arguments.of("密码=123456", "密码=[REDACTED]"),
                Arguments.of("密码：\"123456\"", "密码：\"[REDACTED]\""),
                // 引号值必须认转义：\" 不能提前闭合，否则值只脱敏一半、结构还被脱坏
                Arguments.of("密码：\"a\\\"b\"", "密码：\"[REDACTED]\""),
                Arguments.of("密码=\"a\\\"b\"", "密码=\"[REDACTED]\""),
                // 与字段规则同口径：同一个引号值在两条规则里不能得到不同结论
                Arguments.of("<input type=\"password\" value=\"a\\\"b\">",
                        "<input type=\"password\" value=\"[REDACTED]\">"),
                // 空引号值是"值为空"，不是"没值"：不能把下一行整行脱敏
                Arguments.of("密码：\"\"\n用户登录成功", "密码：\"\"\n用户登录成功"),
                Arguments.of("密码： ''\nadmin", "密码： ''\nadmin"),
                // 分隔符变体：全角写法在原文里不会被归一化，必须各列一条
                Arguments.of("密码＝123456", "密码＝[REDACTED]"),
                Arguments.of("密码＝ 123456", "密码＝ [REDACTED]"),
                Arguments.of("密码\u3000：\u3000123456", "密码\u3000：\u3000[REDACTED]"),
                // 跨行取值
                Arguments.of("密码：\n123456", "密码：\n[REDACTED]"),
                Arguments.of("密码：\n\n123456", "密码：\n\n[REDACTED]"),
                Arguments.of("登录请求：\n用户名：admin\n密码：\n123456", "登录请求：\n用户名：admin\n密码：\n[REDACTED]"),
                // 引号片段的分隔符也要认全角：分隔符在原文上判定，归一化管不到它
                Arguments.of("<input type=\"password\" value＝\"abc123\">",
                        "<input type=\"password\" value＝\"[REDACTED]\">"),
                // 跨行取值：Windows 换行。行尾的 \r 绝不能被当成"值"，否则密码原样留下、日志看起来却已处理
                Arguments.of("密码：\r\n123456", "密码：\r\n[REDACTED]"),
                Arguments.of("登录请求：\r\n密码：\r\n123456", "登录请求：\r\n密码：\r\n[REDACTED]"),
                // 不命中：提示词后面是普通文字，不是"提示词 + 值"
                Arguments.of("密码错误次数为3次", "密码错误次数为3次"),
                Arguments.of("服务启动成功", "服务启动成功"),
                Arguments.of("用户登录成功", "用户登录成功"),
                // 中文键值句：提示词不必是整段键名，出现在键名末尾就按"提示词 + 分隔符"取值
                Arguments.of("用户账号：abc，用户密码：def", "用户账号：abc，用户密码：[REDACTED]"),
                // 已知边界：提示词后没有分隔符（含只隔空格）时不取值 ——
                // 放宽会重演"密码错误次数为3次"整段被脱敏（见 evals/README.md「已知边界」）。
                // 这几条是"原始数据直白写成 用户名xxx，密码xxx"的现状，不是产品承诺。
                Arguments.of("用户名张三，密码123456", "用户名张三，密码123456"),
                Arguments.of("用户密码123456", "用户密码123456"),
                Arguments.of("密码 123456", "密码 123456"),
                Arguments.of("密码为123456", "密码为123456"));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("cases")
    @DisplayName("邻近判定：命中即脱敏，非值上下文保持原文")
    void detectsNeighbourValues(String input, String expected) {
        assertThat(redact(input)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("suspectCases")
    @DisplayName("邻近判定：提示词在但值定位不到 → 记疑似，不静默")
    void reportsSuspects(String input) {
        var suspects = RULE.reportSuspects(input);

        assertThat(suspects).containsExactly(SensitiveType.PASSWORD.name());
    }

    static Stream<Arguments> suspectCases() {
        return Stream.of(
                Arguments.of("密码："),
                Arguments.of("密码：\n"),
                Arguments.of("用户登录成功\n密码："));
    }

    @Test
    @DisplayName("空引号值是「值为空」：不构造零长区间，也不把下一行当值")
    void emptyQuotedValueDoesNotConsumeNextLine() {
        String input = "密码：\"\"\n用户登录成功";

        assertThat(RULE.detect(input)).isEmpty();
        assertThat(RULE.reportSuspects(input)).isEmpty();
        assertThat(redact(input)).isEqualTo(input);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("cases")
    @DisplayName("邻近判定：有值就不该记疑似")
    void doesNotReportSuspectWhenValueFound(String input, String expected) {
        assertThat(RULE.reportSuspects(input)).isEmpty();
    }

    @Test
    @DisplayName("跨行取值最多看 2 行：更远的行不取，也不算疑似")
    void lookaheadIsBounded() {
        String input = "密码：\n\n\n123456";

        assertThat(RULE.detect(input)).isEmpty();
        assertThat(RULE.reportSuspects(input)).containsExactly(SensitiveType.PASSWORD.name());
    }

    @Test
    @DisplayName("CRLF 下空行只占一行额度：一行空行 + 下一行值仍可取")
    void lookaheadWithOneCrlfBlankLineFindsValue() {
        String input = "密码：\r\n\r\n123456";

        assertThat(redact(input)).isEqualTo("密码：\r\n\r\n[REDACTED]");
        assertThat(RULE.reportSuspects(input)).isEmpty();
    }

    @Test
    @DisplayName("CRLF 下两行空行用尽额度：值不再取，记疑似")
    void lookaheadIsBoundedWithTwoCrlfBlankLines() {
        String input = "密码：\r\n\r\n\r\n123456";

        assertThat(RULE.detect(input)).isEmpty();
        assertThat(RULE.reportSuspects(input)).containsExactly(SensitiveType.PASSWORD.name());
    }

    @Test
    @DisplayName("全角＝也是字段分隔符：不能把 用户名＝admin 当成密码值")
    void fullWidthEqualsIsAFieldBoundary() {
        for (String separator : List.of("：", ":", "=", "＝")) {
            String input = "密码：\n用户名" + separator + "admin";

            assertThat(RULE.detect(input)).isEmpty();
            assertThat(RULE.reportSuspects(input)).containsExactly(SensitiveType.PASSWORD.name());
        }
    }

    @Test
    @DisplayName("跨行取值不跨越另一个提示词：那是又一句提示，不是值")
    void doesNotSwallowNextHint() {
        String input = "密码：\n用户名：admin";

        assertThat(RULE.detect(input)).isEmpty();
        assertThat(RULE.reportSuspects(input)).containsExactly(SensitiveType.PASSWORD.name());
    }

    @Test
    @DisplayName("引号片段形态：下一个片段自己就是敏感词时不当值（placeholder 不是密码）")
    void doesNotTreatSensitiveWordSegmentAsValue() {
        String input = "<input value=\"password\" placeholder=\"Password\">";

        assertThat(RULE.detect(input)).isEmpty();
        assertThat(redact(input)).isEqualTo(input);
    }

    @Test
    @DisplayName("跨行取值的 200 字符上限：边界两侧都要钉住")
    void crossLineValueLengthBoundary() {
        String atLimit = "密码：\n" + "a".repeat(200);
        String overLimit = "密码：\n" + "a".repeat(201);

        assertThat(redact(atLimit)).isEqualTo("密码：\n[REDACTED]");
        assertThat(redact(overLimit)).isEqualTo(overLimit);
        assertThat(RULE.reportSuspects(overLimit)).containsExactly(SensitiveType.PASSWORD.name());
    }

    @Test
    @DisplayName("跨行候选行里含另一个提示词（且不含分隔符）：那是又一句提示，不是值")
    void doesNotTreatHintLineAsValue() {
        String input = "密码：\n这里写的是密码";

        assertThat(RULE.detect(input)).isEmpty();
        assertThat(RULE.reportSuspects(input)).containsExactly(SensitiveType.PASSWORD.name());
    }

    @Test
    @DisplayName("引号片段形态：敏感词在属性值里时，下一个引号片段是值")
    void detectsQuotedAttributeForm() {
        String input = "<input type=\"password\" value=\"abc123\">";

        assertThat(redact(input)).isEqualTo("<input type=\"password\" value=\"[REDACTED]\">");
    }

    @Test
    @DisplayName("引号片段形态：下一个片段是对象的键而不是值时，不取")
    void doesNotTreatObjectKeyAsValue() {
        String input = "{\"password\":{\"k\":\"v\"}}";

        assertThat(RULE.detect(input)).isEmpty();
    }

    @Test
    @DisplayName("引号片段形态：引号里是整句话，不算敏感词片段")
    void ignoresSentenceInsideQuotes() {
        String input = "msg=\"the password is wrong\"";

        assertThat(RULE.detect(input)).isEmpty();
    }

    @Test
    @DisplayName("紧邻形态：提示词后直接跟值、隔空白、隔“是/为”都能命中")
    void adjacentHintWithoutSeparator() {
        assertThat(redactAdjacent("密码abc")).isEqualTo("密码[REDACTED]");
        assertThat(redactAdjacent("登录密码abc")).isEqualTo("登录密码[REDACTED]");
        assertThat(redactAdjacent("密码 abc")).isEqualTo("密码 [REDACTED]");
        assertThat(redactAdjacent("密码是abc")).isEqualTo("密码是[REDACTED]");
        assertThat(redactAdjacent("密码为abc")).isEqualTo("密码为[REDACTED]");
        assertThat(redactAdjacent("密码是 abc")).isEqualTo("密码是 [REDACTED]");
    }

    @Test
    @DisplayName("紧邻形态不能退化成“提示词 + 任意中文”：密码错误 不是值")
    void adjacentHintDoesNotSwallowChineseText() {
        assertThat(redactAdjacent("密码错误次数为3次")).isEqualTo("密码错误次数为3次");
        assertThat(redactAdjacent("密码是错误")).isEqualTo("密码是错误");
        assertThat(redactAdjacent("密码：abc")).isEqualTo("密码：abc");
    }

    @Test
    @DisplayName("紧邻形态受 max-value-length 约束：超长值不截断脱敏")
    void adjacentHintHonoursMaxLength() {
        assertThat(redactAdjacent("密码abc")).isEqualTo("密码[REDACTED]");
        assertThat(redactAdjacent("密码abcd")).isEqualTo("密码abcd");
    }

    private static String redactAdjacent(String input) {
        var merged = RangeMerger.merge(ADJACENT_RULE.detect(input));
        return RedactionEngine.redact(input, merged, (text, type) -> "[REDACTED]");
    }

    @Test
    @DisplayName("含分隔符的提示词：max-value-length 必须与字段名同一键空间，超长不脱敏并记疑似")
    void valueLimitAppliesToHintWithSeparators() {
        // 词库侧上限存的是 normalizeForCompare（保留 -），提示词查找用 normalizeFieldName（删 -）：
        // 直接查原 map 时 set-cookie 取不到上限，超长值会被整段脱敏
        WordBank wb = new WordBank(2,
                Map.of(SensitiveType.SESSION, Set.of("setcookie")),
                Map.of(SensitiveType.SESSION, Set.of("set-cookie")),
                Map.of(), Set.of(), Set.of(), Set.of(), false,
                Map.of("set-cookie", 3), Map.of());
        ContextRule rule = new ContextRule(wb);

        assertThat(redact(rule, "set-cookie: abcdef")).isEqualTo("set-cookie: abcdef");
        assertThat(rule.reportSuspects("set-cookie: abcdef")).containsExactly(SensitiveType.SESSION.name());
        assertThat(redact(rule, "set-cookie: abc")).isEqualTo("set-cookie: [REDACTED]");
    }

    private static String redact(String input) {
        return redact(RULE, input);
    }

    private static String redact(ContextRule rule, String input) {
        var merged = RangeMerger.merge(rule.detect(input));
        return RedactionEngine.redact(input, merged, (text, type) -> "[REDACTED]");
    }
}
