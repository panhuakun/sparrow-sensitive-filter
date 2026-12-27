package com.sparrow.sensitivefilter.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sparrow.sensitivefilter.core.registry.DefaultSensitiveRuleRegistry;
import com.sparrow.sensitivefilter.core.wordbank.WordBankLoader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 词库加载与规则注册契约。
 *
 * <p>词库现在只接受“示例文本 + 敏感片段”，加载器负责展开；这里钉住展开规则与失败形态。
 */
class WordBankAndRegistryTest {

    @Test
    @DisplayName("内置词库可加载：版本、字段、提示词、格式开关都到位")
    void loadsBuiltInWordBank() {
        var wordBank = WordBankLoader.loadFromClasspath(WordBankLoader.DEFAULT_CLASSPATH_LOCATION);

        assertThat(wordBank.version()).isEqualTo(3);
        assertThat(wordBank.allFieldNames()).contains("password", "secret", "token", "authorization", "username",
                "workid", "userid", "usercode");
        assertThat(wordBank.contextHints().get(SensitiveType.PASSWORD)).contains("密码");
        assertThat(wordBank.contextHints().get(SensitiveType.PERSON_NAME)).contains("姓名", "发件人");
        assertThat(wordBank.enabledPatterns()).contains(SensitiveType.PHONE, SensitiveType.JWT);
        assertThat(wordBank.adjacentHints().get(SensitiveType.PASSWORD)).containsExactly("密码");
        assertThat(wordBank.adjacentHints().get(SensitiveType.SECRET)).containsExactly("密钥");
    }

    @Test
    @DisplayName("PERSON_NAME 示例：user_name 展开为字段，中文提示词展开为提示词与紧邻提示词")
    void personNameSamplesExpand() {
        String yaml = """
                version: 2
                samples:
                  - {text: "user_name=abc", sensitive: "abc", type: PERSON_NAME}
                  - {text: "姓名：abc", sensitive: "abc", type: PERSON_NAME}
                  - {text: "发件人：abc", sensitive: "abc", type: PERSON_NAME}
                """;

        var wordBank = WordBankLoader.load(stream(yaml), "test");

        assertThat(wordBank.fields().get(SensitiveType.PERSON_NAME)).contains("username", "姓名", "发件人");
        assertThat(wordBank.contextHints().get(SensitiveType.PERSON_NAME)).contains("姓名", "发件人");
        assertThat(wordBank.adjacentHints().get(SensitiveType.PERSON_NAME)).contains("姓名", "发件人");
    }

    @Test
    @DisplayName("PERSON_NAME 不能出现在 disabled-patterns：它不是格式类")
    void personNameIsNotADisabledPattern() {
        String yaml = """
                version: 2
                samples:
                  - {text: "user_name=abc", sensitive: "abc", type: PERSON_NAME}
                disabled-patterns: [PERSON_NAME]
                """;

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("只能写格式类");
    }

    @Test
    @DisplayName("带分隔符的示例展开为字段名；中文词条同时展开为邻近提示词")
    void separatorSampleExpandsToFieldAndHint() {
        String yaml = """
                version: 1
                samples:
                  - {text: "密码：abc", sensitive: "abc", type: PASSWORD}
                """;

        var wordBank = WordBankLoader.load(stream(yaml), "test");

        assertThat(wordBank.fields().get(SensitiveType.PASSWORD)).containsExactly("密码");
        assertThat(wordBank.contextHints().get(SensitiveType.PASSWORD)).containsExactly("密码");
        assertThat(wordBank.adjacentHints().get(SensitiveType.PASSWORD)).containsExactly("密码");
    }

    @Test
    @DisplayName("无分隔符的示例展开为紧邻提示词，并带默认 max-value-length")
    void adjacentSampleExpandsToAdjacentHint() {
        String yaml = """
                version: 1
                samples:
                  - {text: "密码abc", sensitive: "abc", type: PASSWORD}
                """;

        var wordBank = WordBankLoader.load(stream(yaml), "test");

        assertThat(wordBank.fields().get(SensitiveType.PASSWORD)).containsExactly("密码");
        assertThat(wordBank.contextHints().get(SensitiveType.PASSWORD)).containsExactly("密码");
        assertThat(wordBank.adjacentHints().get(SensitiveType.PASSWORD)).containsExactly("密码");
        assertThat(wordBank.adjacentValueLimits()).containsEntry("密码", WordBankLoader.DEFAULT_ADJACENT_MAX_LENGTH);
    }

    @Test
    @DisplayName("max-value-length 落到词条上：带分隔符与紧邻两种形态都保存")
    void maxLengthIsStoredOnEntry() {
        String yaml = """
                version: 1
                samples:
                  - {text: "密码：abc", sensitive: "abc", type: PASSWORD, max-value-length: 10}
                  - {text: "口令abc", sensitive: "abc", type: PASSWORD, max-value-length: 6}
                """;

        var wordBank = WordBankLoader.load(stream(yaml), "test");

        assertThat(wordBank.valueLimits()).containsEntry("密码", 10);
        assertThat(wordBank.adjacentValueLimits()).containsEntry("口令", 6);
    }

    @Test
    @DisplayName("顶层 default-adjacent-max-value-length：只约束紧邻形态，不影响字段/邻近")
    void defaultAdjacentMaxValueLengthAppliesToAdjacentOnly() {
        String yaml = """
                version: 1
                default-adjacent-max-value-length: 12
                samples:
                  - {text: "password=abc", sensitive: "abc", type: PASSWORD}
                  - {text: "密码abc", sensitive: "abc", type: PASSWORD}
                """;

        var wordBank = WordBankLoader.load(stream(yaml), "test");

        assertThat(wordBank.valueLimits()).isEmpty();
        assertThat(wordBank.adjacentValueLimits()).containsEntry("密码", 12);
    }

    @Test
    @DisplayName("顶层 default-adjacent-max-value-length 必须是正整数")
    void invalidDefaultAdjacentMaxValueLengthIsRejected() {
        for (String value : List.of("0", "-1", "\"12\"")) {
            String yaml = "version: 1\ndefault-adjacent-max-value-length: " + value
                    + "\nsamples:\n  - {text: \"password=abc\", sensitive: \"abc\", type: PASSWORD}\n";

            assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                    .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                    .hasMessageContaining("正整数");
        }
    }

    @Test
    @DisplayName("未配置顶层默认值时：紧邻仍默认 64，字段/邻近不设上限")
    void absentDefaultKeepsExistingDefaults() {
        String yaml = """
                version: 1
                samples:
                  - {text: "password=abc", sensitive: "abc", type: PASSWORD}
                  - {text: "密码abc", sensitive: "abc", type: PASSWORD}
                """;

        var wordBank = WordBankLoader.load(stream(yaml), "test");

        assertThat(wordBank.valueLimits()).isEmpty();
        assertThat(wordBank.adjacentValueLimits()).containsEntry("密码", 64);
    }

    @Test
    @DisplayName("parse-json-string-values：默认开启，显式 false 可关闭，非布尔值报错")
    void parseJsonStringValuesFlag() {
        String base = """
                version: 1
                samples:
                  - {text: "password=abc", sensitive: "abc", type: PASSWORD}
                """;
        assertThat(WordBankLoader.load(stream(base), "test").parseJsonStringValues()).isTrue();

        String disabled = base + "parse-json-string-values: false\n";
        assertThat(WordBankLoader.load(stream(disabled), "test").parseJsonStringValues()).isFalse();

        String invalid = base + "parse-json-string-values: \"true\"\n";
        assertThatThrownBy(() -> WordBankLoader.load(stream(invalid), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("布尔");
    }

    @Test
    @DisplayName("type 必填：省略时不能静默归为 CUSTOM")
    void missingTypeIsRejected() {
        String yaml = """
                version: 1
                samples:
                  - {text: "appId=abc", sensitive: "abc"}
                """;

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("type");
    }

    @Test
    @DisplayName("sensitive 等于整段示例必须拒绝：没有前后文就无法推导可复用规则")
    void wholeTextSampleIsRejected() {
        String yaml = """
                version: 1
                samples:
                  - {text: "abc", sensitive: "abc", type: PASSWORD}
                """;

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("不能从 text 开头就出现");
    }

    @Test
    @DisplayName("sensitive 必须恰好出现一次：出现 0 次或 2 次都无法确定边界")
    void sensitiveMustBeUnique() {
        for (String sensitive : List.of("xyz", "ab")) {
            String yaml = "version: 1\nsamples:\n  - {text: \"abcabc\", sensitive: \"" + sensitive
                    + "\", type: PASSWORD}\n";

            assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                    .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                    .hasMessageContaining("恰好出现一次");
        }
    }

    @Test
    @DisplayName("无分隔符示例支持紧贴、空白、是/为三种写法，中文词条自动补齐字段/邻近形态")
    void relaxedAdjacentSamplesAreExpanded() {
        for (String text : List.of("密码abc", "密码 abc", "密码是abc", "密码为abc")) {
            String yaml = "version: 1\nsamples:\n  - {text: \"" + text
                    + "\", sensitive: \"abc\", type: PASSWORD}\n";

            var wordBank = WordBankLoader.load(stream(yaml), "test");

            assertThat(wordBank.fields().get(SensitiveType.PASSWORD)).containsExactly("密码");
            assertThat(wordBank.contextHints().get(SensitiveType.PASSWORD)).containsExactly("密码");
            assertThat(wordBank.adjacentHints().get(SensitiveType.PASSWORD)).containsExactly("密码");
        }
    }

    @Test
    @DisplayName("JSON 示例按字段展开：{\"password\":\"abc\"} → 字段 password")
    void jsonSampleExpandsToField() {
        String yaml = """
                version: 1
                samples:
                  - {text: "{\\"password\\":\\"abc\\"}", sensitive: "abc", type: PASSWORD}
                """;

        var wordBank = WordBankLoader.load(stream(yaml), "test");

        assertThat(wordBank.fields().get(SensitiveType.PASSWORD)).containsExactly("password");
        assertThat(wordBank.contextHints()).isEmpty();
        assertThat(wordBank.adjacentHints()).isEmpty();
    }

    @Test
    @DisplayName("ASCII 无分隔符示例只登记为紧邻提示词，不退化成字段名")
    void asciiAdjacentSampleOnlyRegistersAdjacentHint() {
        String yaml = """
                version: 1
                samples:
                  - {text: "password abc", sensitive: "abc", type: PASSWORD}
                """;

        var wordBank = WordBankLoader.load(stream(yaml), "test");

        assertThat(wordBank.fields()).isEmpty();
        assertThat(wordBank.adjacentHints().get(SensitiveType.PASSWORD)).containsExactly("password");
    }

    @Test
    @DisplayName("示例出现未知键必须报错：拼错 max-value-length 不能被静默忽略")
    void unknownSampleKeyIsRejected() {
        String yaml = """
                version: 1
                samples:
                  - {text: "密码：abc", sensitive: "abc", type: PASSWORD, maxLength: 10}
                """;

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("maxLength")
                .hasMessageContaining("未知键");
    }

    @Test
    @DisplayName("示例的 type 不能是格式类：格式类由内置算法识别，不能通过示例定义")
    void patternTypeInSampleIsRejected() {
        String yaml = """
                version: 1
                samples:
                  - {text: "phone=abc", sensitive: "abc", type: PHONE}
                """;

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("格式类");
    }

    @Test
    @DisplayName("同名示例类型冲突必须报错：不能静默按类型优先级挑一个")
    void conflictingTypesAreRejected() {
        String yaml = """
                version: 1
                samples:
                  - {text: "secret=abc", sensitive: "abc", type: SECRET}
                  - {text: "secret=xyz", sensitive: "xyz", type: TOKEN}
                """;

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("不能同时登记为");
    }

    @Test
    @DisplayName("同名词条的 max-value-length 冲突必须报错：不能悄悄取更严或更松")
    void conflictingLimitsAreRejected() {
        String yaml = """
                version: 1
                samples:
                  - {text: "密码：abc", sensitive: "abc", type: PASSWORD, max-value-length: 10}
                  - {text: "密码：xyz", sensitive: "xyz", type: PASSWORD, max-value-length: 20}
                """;

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("max-value-length 与同名词条冲突");
    }

    @Test
    @DisplayName("disabled-patterns 只能写格式类类型；关闭后对应类型不再启用")
    void disabledPatternsAreValidated() {
        String valid = """
                version: 1
                samples:
                  - {text: "password=abc", sensitive: "abc", type: PASSWORD}
                disabled-patterns: [PHONE, JWT]
                """;
        var wordBank = WordBankLoader.load(stream(valid), "test");
        assertThat(wordBank.enabledPatterns())
                .doesNotContain(SensitiveType.PHONE, SensitiveType.JWT)
                .contains(SensitiveType.EMAIL);

        String invalid = """
                version: 1
                samples:
                  - {text: "password=abc", sensitive: "abc", type: PASSWORD}
                disabled-patterns: [PASSWORD]
                """;
        assertThatThrownBy(() -> WordBankLoader.load(stream(invalid), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("只能写格式类");
    }

    @Test
    @DisplayName("max-value-length 必须是正整数：0 / 负数 / 字符串都要当场失败")
    void invalidMaxLengthIsRejected() {
        for (String value : List.of("0", "-1", "\"10\"")) {
            String yaml = "version: 1\nsamples:\n  - {text: \"密码：abc\", sensitive: \"abc\", type: PASSWORD, max-value-length: "
                    + value + "}\n";

            assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                    .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                    .hasMessageContaining("正整数");
        }
    }

    @Test
    @DisplayName("词库缺少 version 必须报错：版本缺失会让 golden 与词库的配套关系无从校验")
    void missingVersionIsRejected() {
        String yaml = "samples:\n  - {text: \"password=abc\", sensitive: \"abc\"}\n";

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("version");
    }

    @Test
    @DisplayName("词库顶层出现未知键必须报错：拼错 exempt-values 会被静默丢弃")
    void unknownTopLevelKeyIsRejected() {
        String yaml = """
                version: 1
                samples:
                  - {text: "password=abc", sensitive: "abc", type: PASSWORD}
                exempt-value: ["***"]
                """;

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("exempt-value")
                .hasMessageContaining("未知键");
    }

    @Test
    @DisplayName("非 UTF-8 词库必须响亮失败：默认解码会静默变成 U+FFFD，中文提示词永远不命中")
    void nonUtf8WordBankIsRejected() {
        byte[] gbk = """
                version: 1
                samples:
                  - {text: "密码：abc", sensitive: "abc"}
                """.getBytes(java.nio.charset.Charset.forName("GBK"));

        assertThatThrownBy(() -> WordBankLoader.load(new ByteArrayInputStream(gbk), "gbk.yml"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("UTF-8");
    }

    @Test
    @DisplayName("重复键必须报错：同一段配置写两遍不能被后者静默覆盖")
    void duplicateKeysAreRejected() {
        String yaml = """
                version: 1
                version: 1
                samples:
                  - {text: "password=abc", sensitive: "abc"}
                """;

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("解析失败");
    }

    @Test
    @DisplayName("非字符串键必须报 WordBankLoadException，而不是裸 ClassCastException")
    void nonStringKeysAreRejectedAsWordBankErrors() {
        String sampleKey = """
                version: 1
                samples:
                  - {text: "password=abc", sensitive: "abc", 123: x}
                """;
        String topKey = """
                version: 1
                123: x
                samples:
                  - {text: "password=abc", sensitive: "abc"}
                """;

        for (String yaml : List.of(sampleKey, topKey)) {
            assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                    .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                    .hasMessageContaining("必须是字符串");
        }
    }

    @Test
    @DisplayName("空词库必须报错：没有词条的过滤器等于什么都不脱敏")
    void emptyWordBankIsRejected() {
        String yaml = "version: 1\nsamples: []\n";

        assertThatThrownBy(() -> WordBankLoader.load(stream(yaml), "test"))
                .isInstanceOf(com.sparrow.sensitivefilter.core.wordbank.WordBankLoadException.class)
                .hasMessageContaining("词库为空");
    }

    @Test
    @DisplayName("重复规则 ID 必须报错，不静默覆盖")
    void duplicateRuleIdIsRejected() {
        DefaultSensitiveRuleRegistry registry = new DefaultSensitiveRuleRegistry();
        registry.register(new FixedRule("dup", SensitiveType.CUSTOM, List.of()));

        assertThatThrownBy(() -> registry.register(new FixedRule("dup", SensitiveType.CUSTOM, List.of())))
                .isInstanceOf(SensitiveFilterExecutionException.class)
                .hasMessageContaining("重复");
    }

    @Test
    @DisplayName("规则顺序按注册顺序保留：启动自检不能随机")
    void registryPreservesRegistrationOrder() {
        DefaultSensitiveRuleRegistry registry = new DefaultSensitiveRuleRegistry();
        registry.register(new FixedRule("first", SensitiveType.CUSTOM, List.of()));
        registry.register(new FixedRule("second", SensitiveType.CUSTOM, List.of()));

        assertThat(registry.getRules()).extracting(SensitiveRule::id).containsExactly("first", "second");
    }

    @Test
    @DisplayName("规则快照不可变：并发过滤期间规则集合保持一致")
    void registrySnapshotIsImmutable() {
        DefaultSensitiveRuleRegistry registry = new DefaultSensitiveRuleRegistry();
        registry.register(new FixedRule("a", SensitiveType.CUSTOM, List.of()));

        var snapshot = registry.getRules();
        registry.register(new FixedRule("b", SensitiveType.CUSTOM, List.of()));

        assertThat(snapshot).hasSize(1);
        assertThat(registry.getRules()).hasSize(2);
    }

    private static ByteArrayInputStream stream(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    /** 固定结果的测试规则。 */
    record FixedRule(String id, SensitiveType type, java.util.List<SensitiveMatch> matches) implements SensitiveRule {
        @Override
        public List<SensitiveMatch> detect(String content) {
            return matches;
        }
    }
}
