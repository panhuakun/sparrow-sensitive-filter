package com.sparrow.sensitivefilter.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import com.sparrow.sensitivefilter.core.internal.TextNormalizer;
import com.sparrow.sensitivefilter.core.rule.FieldRule;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 字段 / 键值对判定：表驱动覆盖整类（形态 × 变体 × 状态）。
 */
class FieldRuleTest {

    private static final FieldRule RULE = new FieldRule(TestWordBanks.standard());
    private static final FieldRule JSON_STRING_RULE = new FieldRule(new WordBank(1,
            java.util.Map.of(SensitiveType.PASSWORD, java.util.Set.of("password")),
            java.util.Map.of(), java.util.Map.of(), java.util.Set.of(), java.util.Set.of(), java.util.Set.of(),
            true, java.util.Map.of(), java.util.Map.of()));

    static Stream<Arguments> cases() {
        return Stream.of(
                // 形态：普通键值对
                Arguments.of("password=123456", "password=[REDACTED]"),
                Arguments.of("password: 123456", "password: [REDACTED]"),
                Arguments.of("password -> 123456", "password -> [REDACTED]"),
                Arguments.of("password := 123456", "password := [REDACTED]"),
                Arguments.of("password [123456]", "password [REDACTED]"),
                // 形态：JSON
                Arguments.of("\"password\":\"123456\"", "\"password\":\"[REDACTED]\""),
                Arguments.of("{\"db\":{\"secret\":\"abc\"}}", "{\"db\":{\"secret\":\"[REDACTED]\"}}"),
                // 形态：认证头
                Arguments.of("Authorization: Bearer abcdef", "Authorization: [REDACTED]"),
                Arguments.of("authorization=abc", "authorization=[REDACTED]"),
                // 认证方案词后没有凭据：只脱敏方案词，不得跨行吞掉下一个字段
                Arguments.of("Authorization: Bearer\nuser=jack", "Authorization: [REDACTED]\nuser=jack"),
                Arguments.of("Authorization: Basic\npassword=123456",
                        "Authorization: [REDACTED]\npassword=[REDACTED]"),
                Arguments.of("Authorization: Bearer\n", "Authorization: [REDACTED]\n"),
                // 变体：大小写 / 下划线 / 驼峰 / 全角 / 零宽
                Arguments.of("PASSWORD=123", "PASSWORD=[REDACTED]"),
                Arguments.of("user_password=123", "user_password=[REDACTED]"),
                Arguments.of("dbPassword=x", "dbPassword=[REDACTED]"),
                Arguments.of("apiKey=x", "apiKey=[REDACTED]"),
                // 多词后缀：Hai-Api-Key / X-Api-Key 命中词库 apiKey，不是任意包含匹配
                Arguments.of("Hai-Api-Key: dummy-api-key", "Hai-Api-Key: [REDACTED]"),
                Arguments.of("{\"Hai-Api-Key\":\"dummy/api+key=\"}", "{\"Hai-Api-Key\":\"[REDACTED]\"}"),
                Arguments.of("x-api-key=dummy", "x-api-key=[REDACTED]"),
                // 用户名键：明文 / URL 编码 / Base64 一律整段替换，不解码也不残留
                Arguments.of("user_name=zhangsan", "user_name=[REDACTED]"),
                Arguments.of("user.name=%E5%BC%A0%E4%B8%89", "user.name=[REDACTED]"),
                Arguments.of("{\"Hai-user-name\":\"emhhbmdzYW4=\"}",
                        "{\"Hai-user-name\":\"[REDACTED]\"}"),
                // 人名：只替换 2~4 个汉字，不吞反引号、转义换行与后续 Markdown
                Arguments.of("姓名：张三", "姓名：[REDACTED]"),
                Arguments.of("姓名：`张三`\\n\\n## File Storage Rules",
                        "姓名：`[REDACTED]`\\n\\n## File Storage Rules"),
                Arguments.of("发件人：李四（附件 hcs.rar）", "发件人：[REDACTED]（附件 hcs.rar）"),
                Arguments.of("accessToken=xyz", "accessToken=[REDACTED]"),
                Arguments.of("ｐａｓｓｗｏｒｄ=123", "ｐａｓｓｗｏｒｄ=[REDACTED]"),
                Arguments.of("pass\u200Bword=123", "pass\u200Bword=[REDACTED]"),
                // 变体：全角分隔符。归一化只作用于键名与值，分隔符在原文上判定，所以必须各自列一条
                Arguments.of("password＝123", "password＝[REDACTED]"),
                Arguments.of("password：123", "password：[REDACTED]"),
                // 变体：不可见格式字符。只列 5 个零宽码点时，下面每一种都能绕过整条规则
                Arguments.of("pass\u00ADword=123", "pass\u00ADword=[REDACTED]"),
                Arguments.of("pass\u200Eword=123", "pass\u200Eword=[REDACTED]"),
                Arguments.of("pass\uFE0Fword=123", "pass\uFE0Fword=[REDACTED]"),
                Arguments.of("pass\u00A0word=123", "pass\u00A0word=[REDACTED]"),
                // 值内部含不可见字符：必须整段脱敏，否则只替换前半段、后半段明文留在日志里
                Arguments.of("password=abc\u200B123", "password=[REDACTED]"),
                Arguments.of("password=abc\u00AD123", "password=[REDACTED]"),
                // 状态：不命中
                Arguments.of("orderId=123456", "orderId=123456"),
                Arguments.of("passwordHash=abc", "passwordHash=abc"),
                Arguments.of("passwordPolicy=8", "passwordPolicy=8"),
                Arguments.of("服务启动成功", "服务启动成功"),
                Arguments.of("服务 启动 成功", "服务 启动 成功"),
                Arguments.of("time 12:30", "time 12:30"),
                // 边界：值不吞掉后续内容
                Arguments.of("token=abc, user=jack", "token=[REDACTED], user=jack"),
                // 值里的 = : / % 属于值本身：只脱敏前半段会把后半段明文留下
                Arguments.of("password=a=b", "password=[REDACTED]"),
                Arguments.of("password=abc==", "password=[REDACTED]"),
                Arguments.of("token=abc=def", "token=[REDACTED]"),
                Arguments.of("credential=user:pass", "credential=[REDACTED]"),
                Arguments.of("password=abc/def", "password=[REDACTED]"),
                // 仍在中文 / 空白 / 逗号处停止：不吞后缀文案
                Arguments.of("password=secret后缀保留", "password=[REDACTED]后缀保留"),
                Arguments.of("password=abc我的密码，后续", "password=[REDACTED]我的密码，后续"),
                Arguments.of("password=abc def", "password=[REDACTED] def"),
                // Cookie / Set-Cookie 的多个 name=value 对一起脱敏
                Arguments.of("Cookie: sessionId=abc123", "Cookie: [REDACTED]"),
                Arguments.of("Set-Cookie: sid=abc123; Path=/; HttpOnly", "Set-Cookie: [REDACTED]"),
                Arguments.of("Cookie: a=b; c=d", "Cookie: [REDACTED]"),
                // JSON 转义引号：值必须整段替换，否则脱敏后 JSON 结构被破坏、值还漏一半
                Arguments.of("{\"password\":\"a\\\"b\"}", "{\"password\":\"[REDACTED]\"}"),
                Arguments.of("{\"password\":\"ab\\\\cd\"}", "{\"password\":\"[REDACTED]\"}"),
                // 跨行取值：最多 2 个换行（与 ContextRule 的"最多看 2 行"一致）
                Arguments.of("password:\nabc123", "password:\n[REDACTED]"),
                Arguments.of("password:\r\nabc123", "password:\r\n[REDACTED]"),
                Arguments.of("password:\n\nabc123", "password:\n\n[REDACTED]"),
                Arguments.of("password:\n\n\nabc123", "password:\n\n\nabc123"),
                // 跨行取到的"值"其实是下一行的另一个字段：那是 key，不是 value
                Arguments.of("password:\nuser=jack", "password:\nuser=jack"),
                Arguments.of("password:\ntoken=abc", "password:\ntoken=abc"),
                // 键名带单边引号：日志里极常见（log: "password=abc"）。早期要求首尾引号成对才剥离，
                // 引号留在键名里 → 查不到词条 → 整条键值对放行、密码明文残留
                Arguments.of("\"password=abc", "\"password=[REDACTED]"),
                Arguments.of("'password=abc", "'password=[REDACTED]"),
                Arguments.of("{\"password=abc", "{\"password=[REDACTED]"),
                Arguments.of("password\"=abc", "password\"=[REDACTED]"),
                Arguments.of("log: \"password=abc\"", "log: \"password=[REDACTED]\""),
                // 箭头分隔符：与邻近规则、词库加载器同一份集合，缺一份就是"密码→脱敏、password→漏判"
                Arguments.of("password→abc", "password→[REDACTED]"),
                Arguments.of("password → abc", "password → [REDACTED]"),
                // 空格类按 Unicode 类别判定：Zs/Zl/Zp 里的任何字符夹进键名都不能让规则失效
                Arguments.of("pass\u2000word=123", "pass\u2000word=[REDACTED]"),
                Arguments.of("pass\u2003word=123", "pass\u2003word=[REDACTED]"),
                Arguments.of("pass\u2028word=123", "pass\u2028word=[REDACTED]"));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("cases")
    @DisplayName("字段判定：命中即脱敏，未命中与豁免一律保持原文")
    void detectsAndRedacts(String input, String expected) {
        assertThat(redact(input)).isEqualTo(expected);
    }

    @Test
    @DisplayName("长文本中段命中：只有敏感片段被替换，前后内容必须原样保留")
    void redactsInTheMiddleOfLongText() {
        String prefix = "前缀".repeat(200);
        String suffix = "后缀保留";
        String input = prefix + "password=secret" + suffix;

        String result = redact(input);

        assertThat(result).isEqualTo(prefix + "password=[REDACTED]" + suffix);
        assertThat(result).doesNotContain("secret");
    }

    @Test
    @DisplayName("键名紧邻中文时仍要命中：日志里写 password= 是最常见形态")
    void redactsKeyAdjacentToChinese() {
        assertThat(redact("日志password=secret")).isEqualTo("日志password=[REDACTED]");
        assertThat(redact("调用接口accessToken=xyz 后缀")).isEqualTo("调用接口accessToken=[REDACTED] 后缀");
    }

    @Test
    @DisplayName("长无分隔符文本不得退化为 O(n²)：16KB 单 token 与长尾必须在 2 秒内返回")
    void longTokenDoesNotDegrade() {
        String token = "A".repeat(16 * 1024);
        assertTimeout(Duration.ofSeconds(2), () -> assertThat(RULE.detect(token)).isEmpty());
        assertTimeout(Duration.ofSeconds(2), () -> assertThat(RULE.detect("msg=ok " + token)).isEmpty());
    }

    @Test
    @DisplayName("长引号值不得递归爆栈：纯文本、大量转义、单引号三种形态都要正常返回")
    void longQuotedValueDoesNotOverflowStack() {
        String plain = "password=\"" + "a".repeat(8000) + "\"";
        String escaped = "password=\"" + "\\\"".repeat(4000) + "\"";
        String singleQuoted = "password='" + "b".repeat(8000) + "'";

        assertThat(redact(plain)).isEqualTo("password=\"[REDACTED]\"");
        assertThat(redact(escaped)).isEqualTo("password=\"[REDACTED]\"");
        assertThat(redact(singleQuoted)).isEqualTo("password='[REDACTED]'");
    }

    @Test
    @DisplayName("键名里的 \\u 转义在转义解析开启时解码后按字段命中")
    void jsonEscapedFieldName() {
        assertThat(redact(JSON_STRING_RULE, "{\"pass\\u0077ord\":\"abc\"}"))
                .isEqualTo("{\"pass\\u0077ord\":\"[REDACTED]\"}");
    }

    @Test
    @DisplayName("合法 JSON：嵌套对象、数组、数字/布尔/null 值都按字段处理")
    void jsonNestedAndScalarValues() {
        assertThat(redact("{\"user\":{\"password\":\"abc\"}}"))
                .isEqualTo("{\"user\":{\"password\":\"[REDACTED]\"}}");
        assertThat(redact("[{\"password\":\"abc\"}]"))
                .isEqualTo("[{\"password\":\"[REDACTED]\"}]");
        assertThat(redact("{\"password\":123}")).isEqualTo("{\"password\":[REDACTED]}");
        assertThat(redact("{\"password\":true}")).isEqualTo("{\"password\":[REDACTED]}");
        assertThat(redact("{\"password\":null}")).isEqualTo("{\"password\":[REDACTED]}");
    }

    @Test
    @DisplayName("合法 JSON：字段值是对象时不整体脱敏，但继续扫描内部字段")
    void jsonObjectValueIsNotWholesaleRedacted() {
        assertThat(redact("{\"password\":{\"k\":\"v\"}}")).isEqualTo("{\"password\":{\"k\":\"v\"}}");
        assertThat(redact("{\"password\":{\"secret\":\"abc\"}}"))
                .isEqualTo("{\"password\":{\"secret\":\"[REDACTED]\"}}");
    }

    @Test
    @DisplayName("不完整 JSON 退回正则路径：仍按字段命中")
    void incompleteJsonFallsBackToRegex() {
        assertThat(redact("{\"password\":\"abc\"")).isEqualTo("{\"password\":\"[REDACTED]\"");
    }

    @Test
    @DisplayName("JSON 字符串里再套 JSON：开启开关后只脱敏内层字段")
    void jsonStringValueIsParsedRecursively() {
        String input = "{\"msg\":\"{\\\"password\\\":\\\"abc\\\"}\"}";

        assertThat(redact(JSON_STRING_RULE, input))
                .isEqualTo("{\"msg\":\"{\\\"password\\\":\\\"[REDACTED]\\\"}\"}");
    }

    @Test
    @DisplayName("JSON 字符串递归：内层键名带转义、两层嵌套也能落回正确原文位置")
    void jsonStringValueRecursionHandlesEscapesAndDepth() {
        assertThat(redact(JSON_STRING_RULE, "{\"msg\":\"{\\\"pass\\\\u0077ord\\\":\\\"abc\\\"}\"}"))
                .isEqualTo("{\"msg\":\"{\\\"pass\\\\u0077ord\\\":\\\"[REDACTED]\\\"}\"}");
        assertThat(redact(JSON_STRING_RULE, "{\"a\":\"{\\\"b\\\":\\\"{\\\\\\\"password\\\\\\\":\\\\\\\"abc\\\\\\\"}\\\"}\"}"))
                .contains("[REDACTED]");
    }

    @Test
    @DisplayName("JSON 字符串递归：关闭开关时外层字符串原样保留")
    void jsonStringValueRecursionCanBeDisabled() {
        String input = "{\"msg\":\"{\\\"password\\\":\\\"abc\\\"}\"}";

        assertThat(redact(input)).isEqualTo(input);
    }

    @Test
    @DisplayName("拐点：大量短字符串的 JSON 仍应是线性开销")
    void jsonWithManyShortStringsStaysLinear() {
        StringBuilder json = new StringBuilder("{");
        for (int i = 0; i < 20_000; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("\"k").append(i).append("\":\"v").append(i).append('"');
        }
        json.append('}');
        String input = json.toString();

        // 早期实现按“剩余原文长度”给每个字符串预分配映射数组：2 万个短字符串 = O(n²) 分配，
        // 单次过滤超过 2 秒。这里给 2 秒上限（当前约 70 ms），只拦数量级退化，不做精确计时。
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(2),
                () -> assertThat(redact(JSON_STRING_RULE, input)).isEqualTo(input));
    }

    @Test
    @DisplayName("整段是被转义过的 JSON：反转义后按字段命中，只替换最内层的值")
    void escapedDocumentIsParsed() {
        String input = "{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\":\\\\\\\"abc\\\\\\\"}\\\"}";

        assertThat(redact(JSON_STRING_RULE, input))
                .isEqualTo("{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\":\\\\\\\"[REDACTED]\\\\\\\"}\\\"}");
    }

    @Test
    @DisplayName("整段转义文档里是数组、键名带 unicode 转义时同样命中")
    void escapedDocumentHandlesArrayAndEscapedKey() {
        assertThat(redact(JSON_STRING_RULE, "[{\\\"password\\\":\\\"abc\\\"}]"))
                .isEqualTo("[{\\\"password\\\":\\\"[REDACTED]\\\"}]");
        assertThat(redact(JSON_STRING_RULE, "{\\\"pass\\\\u0077ord\\\":\\\"abc\\\"}"))
                .isEqualTo("{\\\"pass\\\\u0077ord\\\":\\\"[REDACTED]\\\"}");
    }

    @Test
    @DisplayName("整段转义文档的解析同样受 parse-json-string-values 控制")
    void escapedDocumentFollowsFlag() {
        String input = "{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\":\\\\\\\"abc\\\\\\\"}\\\"}";

        assertThat(redact(input)).isEqualTo(input);
    }

    @Test
    @DisplayName("普通 JSON 里的反斜杠不会被当成转义文档再解一层")
    void normalJsonWithBackslashesIsNotDoubleUnescaped() {
        assertThat(redact("{\"path\":\"c:\\\\tmp\\\\x\",\"password\":\"abc\"}"))
                .isEqualTo("{\"path\":\"c:\\\\tmp\\\\x\",\"password\":\"[REDACTED]\"}");
    }

    @Test
    @DisplayName("截断的 JSON 文本仍然命中：不依赖可解析的完整 JSON")
    void truncatedJsonStillMatches() {
        assertThat(redact(JSON_STRING_RULE, "{\"password\":\"abc"))
                .isEqualTo("{\"password\":\"[REDACTED]");
        assertThat(redact(JSON_STRING_RULE, "{\"msg\":\"{\\\"password\\\":\\\"abc"))
                .isEqualTo("{\"msg\":\"{\\\"password\\\":\\\"[REDACTED]");
        assertThat(redact(JSON_STRING_RULE, "{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\":\\\\\\\"abc"))
                .isEqualTo("{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\":\\\\\\\"[REDACTED]");
    }

    @Test
    @DisplayName("分隔符后带空格/制表符同样命中，转义层与截断场景都成立")
    void whitespaceAfterSeparatorIsSupported() {
        assertThat(redact(JSON_STRING_RULE, "{\"password\": \"abc\"}"))
                .isEqualTo("{\"password\": \"[REDACTED]\"}");
        assertThat(redact(JSON_STRING_RULE, "{\"password\" :   \"abc\"}"))
                .isEqualTo("{\"password\" :   \"[REDACTED]\"}");
        assertThat(redact(JSON_STRING_RULE, "{\"msg\":\"{\\\"password\\\": \\\"abc\\\"}\"}"))
                .isEqualTo("{\"msg\":\"{\\\"password\\\": \\\"[REDACTED]\\\"}\"}");
        assertThat(redact(JSON_STRING_RULE,
                        "{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\": \\\\\\\"abc\\\\\\\"}\\\"}"))
                .isEqualTo("{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\": \\\\\\\"[REDACTED]\\\\\\\"}\\\"}");
        // 截断 + 空格
        assertThat(redact(JSON_STRING_RULE, "{\"msg\":\"{\\\"password\\\": \\\"abc"))
                .isEqualTo("{\"msg\":\"{\\\"password\\\": \\\"[REDACTED]");
    }

    @Test
    @DisplayName("外层键不敏感时继续扫描值内部，普通文本形式的键值对也能命中")
    void scansInsideNonSensitiveValue() {
        assertThat(redact(JSON_STRING_RULE, "{\"msg\":\"password=abc\"}"))
                .isEqualTo("{\"msg\":\"password=[REDACTED]\"}");
        assertThat(redact(JSON_STRING_RULE, "{\"msg\":\"user=jack password=abc\"}"))
                .isEqualTo("{\"msg\":\"user=jack password=[REDACTED]\"}");
        // 没有分隔符的普通文案不能被当成凭据
        assertThat(redact(JSON_STRING_RULE, "{\"note\":\"the password policy is strict\"}"))
                .isEqualTo("{\"note\":\"the password policy is strict\"}");
    }

    @Test
    @DisplayName("max-value-length 与字段名匹配必须同一个键空间：词库写 set-cookie 时三种写法口径一致")
    void valueLimitUsesSameKeySpaceAsFieldMatching() {
        // 加载器按 normalizeForCompare 存上限、按 normalizeFieldName 存字段名；匹配侧若各用一套，
        // setCookie= / set_cookie= 会命中敏感键却拿不到上限 —— 同一个词条两套口径。
        WordBank limited = new WordBank(1,
                java.util.Map.of(SensitiveType.SESSION, java.util.Set.of("setcookie")),
                java.util.Map.of(), java.util.Map.of(), java.util.Set.of(), java.util.Set.of(),
                java.util.Set.of(), false,
                java.util.Map.of("set-cookie", 3), java.util.Map.of());
        FieldRule rule = new FieldRule(limited);

        // 值为 6 字符 > 上限 3：三种写法都必须"按没取到有效值处理"，不能只对其中一种生效
        assertThat(redact(rule, "set-cookie=abcdef")).isEqualTo("set-cookie=abcdef");
        assertThat(redact(rule, "setCookie=abcdef")).isEqualTo("setCookie=abcdef");
        assertThat(redact(rule, "set_cookie=abcdef")).isEqualTo("set_cookie=abcdef");
        assertThat(redact(rule, "SET-COOKIE=abcdef")).isEqualTo("SET-COOKIE=abcdef");
        // 上限之内一律脱敏
        assertThat(redact(rule, "setCookie=abc")).isEqualTo("setCookie=[REDACTED]");
    }

    private static String redact(String input) {
        return redact(RULE, input);
    }

    private static String redact(FieldRule rule, String input) {
        var matches = rule.detect(input);
        if (matches.isEmpty()) {
            return input;
        }
        var merged = com.sparrow.sensitivefilter.core.internal.RangeMerger.merge(matches);
        return com.sparrow.sensitivefilter.core.internal.RedactionEngine.redact(input, merged,
                (text, type) -> "[REDACTED]");
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("cases")
    @DisplayName("字段判定：判定区间、替换结果与二次过滤必须三者一致（幂等契约）")
    void detectionCoversSameRegionsAsRedaction(String input, String expected) {
        WordBank wordBank = TestWordBanks.standard();
        var matches = new FieldRule(wordBank).detect(input);
        var merged = com.sparrow.sensitivefilter.core.internal.RangeMerger.merge(matches);
        for (var match : merged) {
            assertThat(match.start()).isGreaterThanOrEqualTo(0);
            assertThat(match.end()).isLessThanOrEqualTo(input.length());
            assertThat(match.end()).isGreaterThan(match.start());
        }
        // 判定区间必须正好产出期望的替换结果：只断言区间合法性时，脱敏位置错了也发现不了
        assertThat(com.sparrow.sensitivefilter.core.internal.RedactionEngine.redact(input, merged,
                (text, type) -> "[REDACTED]")).isEqualTo(expected);
        // 幂等：对已脱敏文本再过滤一次，结果必须不变（否则导出链路二次过滤会二次破坏结构）
        assertThat(redact(redact(input))).isEqualTo(expected);
    }
}
