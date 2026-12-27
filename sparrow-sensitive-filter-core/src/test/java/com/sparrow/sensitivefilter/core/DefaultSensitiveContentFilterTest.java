package com.sparrow.sensitivefilter.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import com.sparrow.sensitivefilter.core.wordbank.WordBankLoader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 过滤器端到端契约：命中、豁免、分块、失败响亮化、统计口径。
 */
class DefaultSensitiveContentFilterTest {

    private static SensitiveContentFilter filterWith(SensitiveRule... rules) {
        var builder = SensitiveContentFilter.builder().wordBank(TestWordBanks.standard());
        for (SensitiveRule rule : rules) {
            builder.addRule(rule);
        }
        return builder.build();
    }

    @Test
    @DisplayName("命中即脱敏，未命中原样返回")
    void filtersAndKeepsCleanText() {
        SensitiveContentFilter filter = filterWith();

        assertThat(filter.filter("password=123456")).isEqualTo("password=[REDACTED]");
        assertThat(filter.filter("orderId=123456")).isEqualTo("orderId=123456");
    }

    @Test
    @DisplayName("null 返回 null，空串返回空串")
    void handlesNullAndEmpty() {
        SensitiveContentFilter filter = filterWith();

        assertThat(filter.filter(null)).isNull();
        assertThat(filter.filter("")).isEmpty();
    }

    @Test
    @DisplayName("长文本自动分块：超过分块大小不再拒绝，每一行都照样脱敏")
    void longTextIsChunkedInsteadOfRejected() {
        SensitiveContentFilter filter = filterWith();
        FilterOptions options = new FilterOptions("[REDACTED]", true, true, true, 16,
                FallbackPolicy.MARK_AND_PASS);
        String input = "password=aaa\npassword=bbb\npassword=ccc";

        FilterResult result = filter.filterWithDetails(input, options);

        assertThat(result.filtered()).isTrue();
        assertThat(result.matchCount()).isEqualTo(3);
        assertThat(result.content()).isEqualTo("password=[REDACTED]\npassword=[REDACTED]\npassword=[REDACTED]");
    }

    @Test
    @DisplayName("长引号值不得把正则栈打爆：8000 字符的引号值照样整段脱敏")
    void longQuotedValueDoesNotOverflowStack() {
        SensitiveContentFilter filter = filterWith();
        // 原始报障形态：Java 正则的 (?:…)* 每重复一次递归一层，5K 字符就 StackOverflowError
        String input = "password=\"" + "a".repeat(8000) + "\"";

        FilterResult result = filter.filterWithDetails(input);

        // 引号本身保留（JSON 结构不能脱坏），只替换引号里的值
        assertThat(result.content()).isEqualTo("password=\"[REDACTED]\"");
        assertThat(result.matchCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("键与值被分块边界分开时仍命中：块间带上下文行，命中按起点只记一次")
    void fieldSpanningChunkBoundaryIsDetected() {
        SensitiveContentFilter filter = filterWith();
        FilterOptions options = new FilterOptions("[REDACTED]", true, true, true, 45,
                FallbackPolicy.MARK_AND_PASS);
        String input = "a".repeat(30) + "\npassword:\n123456";

        FilterResult result = filter.filterWithDetails(input, options);

        // 边界落在 "password:" 行之后：只看单块会分别看到"只有键"和"只有值"
        assertThat(result.content()).isEqualTo("a".repeat(30) + "\npassword:\n[REDACTED]");
        assertThat(result.matchCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("跨行邻近取值被分块边界分开时仍命中：提示词在前一块、值在后一块")
    void contextHintSpanningChunkBoundaryIsDetected() {
        SensitiveContentFilter filter = filterWith();
        FilterOptions options = new FilterOptions("[REDACTED]", true, true, true, 45,
                FallbackPolicy.MARK_AND_PASS);
        String input = "a".repeat(30) + "\n密码：\n123456";

        FilterResult result = filter.filterWithDetails(input, options);

        assertThat(result.content()).isEqualTo("a".repeat(30) + "\n密码：\n[REDACTED]");
        assertThat(result.sensitiveTypes()).containsExactly(SensitiveType.PASSWORD);
    }

    @Test
    @DisplayName("单行超过分块大小时整行一块：不会从引号/键值中间切开")
    void oversizedSingleLineIsScannedAsOneChunk() {
        SensitiveContentFilter filter = filterWith();
        FilterOptions options = new FilterOptions("[REDACTED]", true, true, true, 10,
                FallbackPolicy.MARK_AND_PASS);
        String input = "x".repeat(100) + " password=123456";

        FilterResult result = filter.filterWithDetails(input, options);

        assertThat(result.content()).isEqualTo("x".repeat(100) + " password=[REDACTED]");
    }

    @Test
    @DisplayName("跨多行的 PEM 私钥块不被分块切断：跨块边界仍整块脱敏")
    void pemBlockStraddlingChunkBoundaryIsDetected() {
        WordBank wordBank = WordBank.of(1, Map.of(), Map.of(), Set.of(), Set.of(),
                Set.of(SensitiveType.PRIVATE_KEY));
        SensitiveContentFilter filter = SensitiveContentFilter.builder().wordBank(wordBank).build();
        FilterOptions options = new FilterOptions("[REDACTED]", true, true, true, 20,
                FallbackPolicy.MARK_AND_PASS);
        String pem = "-----BEGIN RSA PRIVATE KEY-----\n"
                + "MIIEowIBAAKCAQEA\n"
                + "AAAABBBBCCCCDDDD\n"
                + "-----END RSA PRIVATE KEY-----";
        String input = "line1\nline2\nline3\n" + pem + "\nline4";

        FilterResult result = filter.filterWithDetails(input, options);

        assertThat(result.content()).isEqualTo("line1\nline2\nline3\n[REDACTED]\nline4");
        assertThat(result.sensitiveTypes()).containsExactly(SensitiveType.PRIVATE_KEY);
    }

    @Test
    @DisplayName("分块不改变语义：≥64KB 输入的分块结果与整段扫描逐字一致")
    void chunkingDoesNotChangeResult() {
        // 词库要开 PRIVATE_KEY：默认测试词库的格式类是全关的，私钥块本来就不会被检测
        WordBank wordBank = new WordBank(1,
                Map.of(SensitiveType.PASSWORD, Set.of("password")),
                Map.of(), Map.of(), Set.of(), Set.of(),
                Set.of(SensitiveType.PRIVATE_KEY), false, Map.of(), Map.of());
        SensitiveContentFilter filter = SensitiveContentFilter.builder().wordBank(wordBank).build();
        StringBuilder sb = new StringBuilder();
        // 每行带一段填充：900 行即可超过 64KB，而命中数（900 + 2）仍在 1000 的上限之内 ——
        // 超过上限本来就该响亮失败，那是另一条契约，不在这里混着验。
        for (int i = 0; i < 900; i++) {
            sb.append("x".repeat(100)).append(" password=p").append(i).append('\n');
        }
        sb.append("-----BEGIN RSA PRIVATE KEY-----\nMIIEow\n-----END RSA PRIVATE KEY-----\n");
        sb.append("msg=\"password=inner\"\n");
        String input = sb.toString();
        assertThat(input.length()).isGreaterThan(FilterOptions.DEFAULT_MAX_LENGTH);

        FilterResult chunked = filter.filterWithDetails(input);
        FilterResult whole = filter.filterWithDetails(input,
                new FilterOptions("[REDACTED]", true, true, true, 1 << 20, FallbackPolicy.MARK_AND_PASS));

        assertThat(chunked.content()).isEqualTo(whole.content());
        assertThat(chunked.matchCount()).isEqualTo(whole.matchCount());
        assertThat(chunked.content()).doesNotContain("p899").doesNotContain("MIIEow").doesNotContain("inner");
    }

    @Test
    @DisplayName("豁免优先于一切敏感判定：已打码的值与豁免字段名不再脱敏")
    void exemptionsWin() {
        WordBank wordBank = new WordBank(1,
                Map.of(SensitiveType.PASSWORD, Set.of("password"),
                        SensitiveType.AUTH, Set.of("authorization")),
                Map.of(), Map.of(),
                Set.of("authorization"),
                Set.of("***"),
                Set.of(), false, Map.of(), Map.of());
        SensitiveContentFilter filter = SensitiveContentFilter.builder().wordBank(wordBank).build();

        assertThat(filter.filter("password=***")).isEqualTo("password=***");
        assertThat(filter.filter("authorization=abc")).isEqualTo("authorization=abc");
        assertThat(filter.filter("user_authorization=abc")).isEqualTo("user_authorization=abc");
        // 豁免不传染：别的键照常脱敏
        assertThat(filter.filter("password=abc")).isEqualTo("password=[REDACTED]");
    }

    @Test
    @DisplayName("幂等：对已脱敏文本再过滤一次结果不变")
    void filteringIsIdempotent() {
        SensitiveContentFilter filter = filterWith();

        for (String input : List.of("password=123456", "{\"password\":\"abc\"}",
                "Cookie: sid=abc; Path=/", "密码：123456", "orderId=123456")) {
            String once = filter.filter(input);
            assertThat(filter.filter(once)).as("幂等：%s", input).isEqualTo(once);
        }
    }

    @Test
    @DisplayName("疑似项跨块去重：同一类型只报一次，不随块数膨胀")
    void suspectsAreDeduplicatedAcrossChunks() {
        SensitiveContentFilter filter = filterWith();
        FilterOptions options = new FilterOptions("[REDACTED]", true, true, true, 10,
                FallbackPolicy.MARK_AND_PASS);
        String input = "密码：\n密码：\n密码：";

        FilterResult result = filter.filterWithDetails(input, options);

        assertThat(result.suspects()).containsExactly(SensitiveType.PASSWORD.name());
    }

    @Test
    @DisplayName("规则执行异常必须抛出专用异常，绝不返回原文")
    void detectorFailureIsLoud() {
        SensitiveContentFilter filter = filterWith(new SensitiveRule() {
            @Override
            public String id() {
                return "boom";
            }

            @Override
            public SensitiveType type() {
                return SensitiveType.CUSTOM;
            }

            @Override
            public List<SensitiveMatch> detect(String content) {
                throw new IllegalStateException("模拟检测器崩溃");
            }
        });

        assertThatThrownBy(() -> filter.filter("password=123456"))
                .isInstanceOf(SensitiveFilterExecutionException.class)
                .hasMessageContaining("boom")
                .hasMessageNotContaining("123456");
    }

    @Test
    @DisplayName("统计口径：matchCount 是合并后的区间数，结果里不含任何原文片段")
    void resultCarriesStatisticsOnly() {
        SensitiveContentFilter filter = filterWith();

        FilterResult result = filter.filterWithDetails("password=123456 token=abc");

        assertThat(result.filtered()).isTrue();
        assertThat(result.matchCount()).isEqualTo(2);
        assertThat(result.sensitiveTypes()).containsExactlyInAnyOrder(SensitiveType.PASSWORD, SensitiveType.TOKEN);
        assertThat(result.ruleIds()).containsExactly("field-name");
        assertThat(result.content()).doesNotContain("123456").doesNotContain("abc");
    }

    @Test
    @DisplayName("单条命中区间数超过上限 → 响亮失败，不截断输出")
    void tooManyMatchesFailLoudly() {
        SensitiveContentFilter filter = filterWith();
        String input = "password=a ".repeat(FilterOptions.DEFAULT_MAX_MATCHES + 1);

        assertThatThrownBy(() -> filter.filter(input))
                .isInstanceOf(SensitiveFilterExecutionException.class)
                .hasMessageContaining(String.valueOf(FilterOptions.DEFAULT_MAX_MATCHES))
                .hasMessageNotContaining("password=a");
    }

    @Test
    @DisplayName("重叠命中只替换一次：同区域被多条规则命中也只出一处替换串")
    void overlappingMatchesAreMerged() {
        SensitiveContentFilter filter = filterWith(new SensitiveRule() {
            @Override
            public String id() {
                return "overlap";
            }

            @Override
            public SensitiveType type() {
                return SensitiveType.CUSTOM;
            }

            @Override
            public List<SensitiveMatch> detect(String content) {
                int start = content.indexOf("123456");
                return List.of(new SensitiveMatch(start, start + 6, SensitiveType.CUSTOM, "overlap"));
            }
        });

        String result = filter.filter("password=123456");

        assertThat(result).isEqualTo("password=[REDACTED]");
        assertThat(result).doesNotContain("[REDACTED][REDACTED]");
    }

    @Test
    @DisplayName("值命中豁免名单则不脱敏：已打码的值不能再被套一层")
    void exemptValuesAreKept() {
        SensitiveContentFilter filter = filterWith();

        assertThat(filter.filter("password=***")).isEqualTo("password=***");
        assertThat(filter.filter("password=******")).isEqualTo("password=******");
    }

    @Test
    @DisplayName("示例词库：无分隔符紧邻形态能脱敏，中文提示词不会被整段误杀")
    void adjacentSampleFromWordBank() {
        SensitiveContentFilter filter = filterFromYaml("""
                version: 1
                samples:
                  - {text: "密码abc", sensitive: "abc", type: PASSWORD, max-value-length: 10}
                """);

        assertThat(filter.filter("密码abc")).isEqualTo("密码[REDACTED]");
        assertThat(filter.filter("密码abc123")).isEqualTo("密码[REDACTED]");
        assertThat(filter.filter("密码 abc123")).isEqualTo("密码 [REDACTED]");
        assertThat(filter.filter("密码是abc123")).isEqualTo("密码是[REDACTED]");
        assertThat(filter.filter("密码为abc123")).isEqualTo("密码为[REDACTED]");
        assertThat(filter.filter("密码：abc123")).isEqualTo("密码：[REDACTED]");
        assertThat(filter.filter("密码错误次数为3次")).isEqualTo("密码错误次数为3次");
        assertThat(filter.filter("密码是错误")).isEqualTo("密码是错误");
    }

    @Test
    @DisplayName("示例词库：max-value-length 对分隔符形态同样生效，超长值不截断脱敏")
    void sampleMaxLengthAppliesToSeparatorValue() {
        SensitiveContentFilter filter = filterFromYaml("""
                version: 1
                samples:
                  - {text: "密码：abc", sensitive: "abc", type: PASSWORD, max-value-length: 3}
                """);

        FilterResult shortValue = filter.filterWithDetails("密码：abc");
        FilterResult longValue = filter.filterWithDetails("密码：abcd");

        assertThat(shortValue.content()).isEqualTo("密码：[REDACTED]");
        assertThat(longValue.content()).isEqualTo("密码：abcd");
        assertThat(longValue.suspects()).containsExactly(SensitiveType.PASSWORD.name());
    }

    @Test
    @DisplayName("示例词库：字段形态也遵守 max-value-length")
    void sampleMaxLengthAppliesToFieldValue() {
        SensitiveContentFilter filter = filterFromYaml("""
                version: 1
                samples:
                  - {text: "password=abc", sensitive: "abc", type: PASSWORD, max-value-length: 3}
                """);

        assertThat(filter.filter("password=abc")).isEqualTo("password=[REDACTED]");
        assertThat(filter.filter("password=abcd")).isEqualTo("password=abcd");
    }

    private static SensitiveContentFilter filterFromYaml(String yaml) {
        WordBank wordBank = WordBankLoader.load(
                new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), "test");
        return SensitiveContentFilter.builder().wordBank(wordBank).build();
    }

    @Test
    @DisplayName("内置词库：api key 头与人名键值/显示名脱敏，且不破坏 JSON/转义结构")
    void builtInRedactsApiKeyAndPersonNames() {
        SensitiveContentFilter filter = SensitiveContentFilter.createDefault();

        assertThat(filter.filter("Hai-Api-Key: dummy-api-key")).isEqualTo("Hai-Api-Key: [REDACTED]");
        assertThat(filter.filter("x-api-key=dummy")).isEqualTo("x-api-key=[REDACTED]");
        assertThat(filter.filter("{\"Hai-Api-Key\":\"dummy/api+key=\"}"))
                .isEqualTo("{\"Hai-Api-Key\":\"[REDACTED]\"}");
        assertThat(filter.filter("user_name=%E5%BC%A0%E4%B8%89")).isEqualTo("user_name=[REDACTED]");
        assertThat(filter.filter("user.name=%E5%BC%A0%E4%B8%89")).isEqualTo("user.name=[REDACTED]");
        assertThat(filter.filter("{\"Hai-user-name\":\"emhhbmdzYW4=\"}"))
                .isEqualTo("{\"Hai-user-name\":\"[REDACTED]\"}");
        assertThat(filter.filter("姓名：`张三`\\n\\n## File Storage Rules"))
                .isEqualTo("姓名：`[REDACTED]`\\n\\n## File Storage Rules");
        assertThat(filter.filter("发件人：李四（附件 hcs.rar）"))
                .isEqualTo("发件人：[REDACTED]（附件 hcs.rar）");
        assertThat(filter.filter("张三<[REDACTED]>")).isEqualTo("[REDACTED]<[REDACTED]>");
        assertThat(filter.filter("PowerMail<[REDACTED]>")).isEqualTo("PowerMail<[REDACTED]>");

        FilterResult result = filter.filterWithDetails("Hai-Api-Key: dummy-api-key");
        assertThat(result.sensitiveTypes()).containsExactly(SensitiveType.SECRET);
        FilterResult person = filter.filterWithDetails("user_name=zhangsan");
        assertThat(person.sensitiveTypes()).containsExactly(SensitiveType.PERSON_NAME);
        // 用户 / 工号标识：work.id、user.id、Hai-user-code 整段替换
        assertThat(filter.filter("work.id=P56000222,user.id=E5175AE74458075BE040930A22FC614E"))
                .isEqualTo("work.id=[REDACTED],user.id=[REDACTED]");
        assertThat(filter.filter("{\"Hai-user-code\":\"UDU2MDAwMjIy\"}"))
                .isEqualTo("{\"Hai-user-code\":\"[REDACTED]\"}");
        assertThat(filter.filter("work_id=12345 userId=67890"))
                .isEqualTo("work_id=[REDACTED] userId=[REDACTED]");
    }

    @Test
    @DisplayName("内置词库支持紧邻三种写法：紧贴、空白、是/为 都能脱敏，中文文案不误杀")
    void builtInAdjacentSample() {
        SensitiveContentFilter filter = SensitiveContentFilter.createDefault();

        assertThat(filter.filter("密码abc123")).isEqualTo("密码[REDACTED]");
        assertThat(filter.filter("密码 abc123")).isEqualTo("密码 [REDACTED]");
        assertThat(filter.filter("密码是abc123")).isEqualTo("密码是[REDACTED]");
        assertThat(filter.filter("密码为abc123")).isEqualTo("密码为[REDACTED]");
        assertThat(filter.filter("密钥abc123")).isEqualTo("密钥[REDACTED]");
        assertThat(filter.filter("密钥是abc123")).isEqualTo("密钥是[REDACTED]");
        assertThat(filter.filter("密码错误次数为3次")).isEqualTo("密码错误次数为3次");
        assertThat(filter.filter("密码是错误")).isEqualTo("密码是错误");
    }

    @Test
    @DisplayName("只配分隔符形态的中文词条，也会自动获得紧贴/空白/是/为 三种紧邻写法")
    void chineseSeparatorSampleAlsoEnablesRelaxedForms() {
        SensitiveContentFilter filter = filterFromYaml("""
                version: 1
                samples:
                  - {text: "密码：abc", sensitive: "abc", type: PASSWORD}
                """);

        assertThat(filter.filter("密码=abc123")).isEqualTo("密码=[REDACTED]");
        assertThat(filter.filter("密码：abc123")).isEqualTo("密码：[REDACTED]");
        assertThat(filter.filter("密码abc123")).isEqualTo("密码[REDACTED]");
        assertThat(filter.filter("密码 abc123")).isEqualTo("密码 [REDACTED]");
        assertThat(filter.filter("密码是abc123")).isEqualTo("密码是[REDACTED]");
        assertThat(filter.filter("密码为abc123")).isEqualTo("密码为[REDACTED]");
    }

    @Test
    @DisplayName("JSON 字符串里再套 JSON：默认只脱敏内层 password，外层 msg 结构保留")
    void jsonStringValueRedactsOnlyInnerField() {
        SensitiveContentFilter filter = SensitiveContentFilter.createDefault();
        String input = "{\"msg\":\"{\\\"password\\\":\\\"abc\\\"}\"}";

        assertThat(filter.filter(input))
                .isEqualTo("{\"msg\":\"{\\\"password\\\":\\\"[REDACTED]\\\"}\"}");
    }

    @Test
    @DisplayName("三种 JSON 形态都能只脱敏最内层 password：普通 JSON / 一层字符串 / 整段转义")
    void jsonShapesAllRedactInnermostValue() {
        SensitiveContentFilter filter = SensitiveContentFilter.createDefault();

        assertThat(filter.filter("{\"password\":\"abc\"}"))
                .isEqualTo("{\"password\":\"[REDACTED]\"}");
        assertThat(filter.filter("{\"msg\":\"{\\\"password\\\":\\\"abc\\\"}\"}"))
                .isEqualTo("{\"msg\":\"{\\\"password\\\":\\\"[REDACTED]\\\"}\"}");
        // 整段本身就是“转义后的 JSON 文档”：日志把内层 JSON 当字符串再输出一次
        assertThat(filter.filter("{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\":\\\\\\\"abc\\\\\\\"}\\\"}"))
                .isEqualTo("{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\":\\\\\\\"[REDACTED]\\\\\\\"}\\\"}");
        // 生产报文会被截断：全文不是合法 JSON，也必须命中，且保留开引号
        assertThat(filter.filter("{\"msg\":\"{\\\"password\\\":\\\"abc"))
                .isEqualTo("{\"msg\":\"{\\\"password\\\":\\\"[REDACTED]");
        // 冒号后带空格（最常见的序列化格式）
        assertThat(filter.filter("{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\": \\\\\\\"abc\\\\\\\"}\\\"}"))
                .isEqualTo("{\\\"msg\\\":\\\"{\\\\\\\"password\\\\\\\": \\\\\\\"[REDACTED]\\\\\\\"}\\\"}");
    }

    @Test
    @DisplayName("parse-json-string-values=false：关闭 JSON 字符串递归，外层字符串原样保留")
    void jsonStringValueParsingCanBeDisabled() {
        SensitiveContentFilter filter = filterFromYaml("""
                version: 1
                parse-json-string-values: false
                samples:
                  - {text: "password=abc", sensitive: "abc", type: PASSWORD}
                """);
        String input = "{\"msg\":\"{\\\"password\\\":\\\"abc\\\"}\"}";

        assertThat(filter.filter(input)).isEqualTo(input);
    }

    @Test
    @DisplayName("识别不确定 + BLOCK_RECORD → 整条屏蔽")
    void blockRecordFallbackBlocksWholeRecord() {
        SensitiveContentFilter filter = filterWith();
        FilterOptions options = new FilterOptions("[REDACTED]", true, true, true, 65536,
                FallbackPolicy.BLOCK_RECORD);

        FilterResult result = filter.filterWithDetails("密码：", options);

        assertThat(result.blocked()).isTrue();
        assertThat(result.content()).isEqualTo("[REDACTED]");
        assertThat(result.suspects()).containsExactly(SensitiveType.PASSWORD.name());
    }

    @Test
    @DisplayName("识别不确定 + MARK_AND_PASS → 放行但记疑似，不静默")
    void markAndPassKeepsContentButReportsSuspect() {
        SensitiveContentFilter filter = filterWith();

        FilterResult result = filter.filterWithDetails("密码：");

        assertThat(result.blocked()).isFalse();
        assertThat(result.content()).isEqualTo("密码：");
        assertThat(result.suspects()).containsExactly(SensitiveType.PASSWORD.name());
    }

    @Test
    @DisplayName("越界区间按契约判「过滤失败」：必须是有域意义的异常，不能漏出下标越界")
    void outOfBoundsMatchFailsLoudly() {
        SensitiveContentFilter filter = filterWith(new SensitiveRule() {
            @Override
            public String id() {
                return "out-of-bounds";
            }

            @Override
            public SensitiveType type() {
                return SensitiveType.CUSTOM;
            }

            @Override
            public List<SensitiveMatch> detect(String content) {
                return List.of(new SensitiveMatch(0, content.length() + 10, SensitiveType.CUSTOM, "out-of-bounds"));
            }
        });

        assertThatThrownBy(() -> filter.filter("password=123456"))
                .isInstanceOf(SensitiveFilterExecutionException.class)
                .hasMessageContaining("out-of-bounds")
                .hasMessageContaining("越界");
    }

    @Test
    @DisplayName("规则列表里含 null 元素 → 也必须是过滤失败，不能漏出 NPE")
    void nullMatchElementFailsLoudly() {
        SensitiveContentFilter filter = filterWith(new SensitiveRule() {
            @Override
            public String id() {
                return "null-element";
            }

            @Override
            public SensitiveType type() {
                return SensitiveType.CUSTOM;
            }

            @Override
            public List<SensitiveMatch> detect(String content) {
                return java.util.Collections.singletonList(null);
            }
        });

        assertThatThrownBy(() -> filter.filter("password=123456"))
                .isInstanceOf(SensitiveFilterExecutionException.class)
                .hasMessageContaining("null-element")
                .hasMessageContaining("null");
    }

    @Test
    @DisplayName("自定义规则收集疑似项时崩溃 → 同样是过滤失败，而不是裸 RuntimeException")
    void suspectReporterFailureIsLoud() {
        SensitiveContentFilter filter = filterWith(new ThrowingSuspectReporterRule());

        assertThatThrownBy(() -> filter.filter("password=123456"))
                .isInstanceOf(SensitiveFilterExecutionException.class)
                .hasMessageContaining("suspect-boom");
    }

    /** 检测正常、疑似项收集崩溃的规则。 */
    private static final class ThrowingSuspectReporterRule implements SensitiveRule, SensitiveSuspectReporter {

        @Override
        public String id() {
            return "suspect-boom";
        }

        @Override
        public SensitiveType type() {
            return SensitiveType.CUSTOM;
        }

        @Override
        public List<SensitiveMatch> detect(String content) {
            return List.of();
        }

        @Override
        public List<String> reportSuspects(String content) {
            throw new IllegalStateException("模拟疑似项收集崩溃");
        }
    }

    @Test
    @DisplayName("空引号值是「值为空」：不抛异常、不记疑似、也不吞下一行")
    void emptyQuotedValueIsNotAValue() {
        SensitiveContentFilter filter = filterWith();

        FilterResult result = filter.filterWithDetails("密码：\"\"\n用户登录成功");

        assertThat(result.content()).isEqualTo("密码：\"\"\n用户登录成功");
        assertThat(result.filtered()).isFalse();
        assertThat(result.suspects()).isEmpty();
    }

    @Test
    @DisplayName("options 为 null → 明确的参数异常，而不是首次取值时的裸 NPE")
    void nullOptionsIsRejected() {
        SensitiveContentFilter filter = filterWith();

        assertThatThrownBy(() -> filter.filter("password=1", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("过滤选项");
    }

    @Test
    @DisplayName("过滤器构造缺依赖必须在初始化期失败，而不是首次过滤时抛裸 NPE")
    void constructorRejectsMissingDependencies() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new DefaultSensitiveContentFilter(null,
                                new com.sparrow.sensitivefilter.core.registry.DefaultSensitiveRuleRegistry(),
                                null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("词库");
    }

    @Test
    @DisplayName("自定义规则不得占用内置规则 ID：内置 ID 同样受全局唯一约束")
    void customRuleCannotReuseBuiltInRuleId() {
        assertThatThrownBy(() -> filterWith(new SensitiveRule() {
            @Override
            public String id() {
                return "field-name";
            }

            @Override
            public SensitiveType type() {
                return SensitiveType.CUSTOM;
            }

            @Override
            public List<SensitiveMatch> detect(String content) {
                return List.of();
            }
        }))
                .isInstanceOf(SensitiveFilterExecutionException.class)
                .hasMessageContaining("field-name")
                .hasMessageContaining("内置规则");
    }

    @Test
    @DisplayName("规则返回 null 而不是空列表 → 响亮失败，不当作「没命中」")
    void nullMatchesFailLoudly() {
        SensitiveContentFilter filter = filterWith(new SensitiveRule() {
            @Override
            public String id() {
                return "null-rule";
            }

            @Override
            public SensitiveType type() {
                return SensitiveType.CUSTOM;
            }

            @Override
            public List<SensitiveMatch> detect(String content) {
                return null;
            }
        });

        assertThatThrownBy(() -> filter.filter("password=123456"))
                .isInstanceOf(SensitiveFilterExecutionException.class)
                .hasMessageContaining("null-rule");
    }

    @Test
    @DisplayName("规则级优先级参与合并：priority() 大者胜，即使它的类型优先级更低")
    void rulePriorityWinsOverTypePriority() {
        SensitiveContentFilter filter = filterWith(new SensitiveRule() {
            @Override
            public String id() {
                return "aaa-high-priority";
            }

            @Override
            public SensitiveType type() {
                // 类型优先级最低（CUSTOM=10），全靠规则优先级翻盘
                return SensitiveType.CUSTOM;
            }

            @Override
            public int priority() {
                return 9999;
            }

            @Override
            public List<SensitiveMatch> detect(String content) {
                int start = content.indexOf("123456");
                return List.of(new SensitiveMatch(start, start + 6, SensitiveType.CUSTOM, "aaa-high-priority", priority()));
            }
        });

        FilterResult result = filter.filterWithDetails("password=123456");

        assertThat(result.content()).isEqualTo("password=[REDACTED]");
        assertThat(result.sensitiveTypes()).containsExactly(SensitiveType.CUSTOM);
        assertThat(result.ruleIds()).containsExactly("aaa-high-priority");
    }

    @Test
    @DisplayName("未注册词库不允许构造过滤器")
    void wordBankIsRequired() {
        assertThatThrownBy(() -> SensitiveContentFilter.builder().build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("词库");
    }
}
