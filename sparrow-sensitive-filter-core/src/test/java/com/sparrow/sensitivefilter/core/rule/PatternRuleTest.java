package com.sparrow.sensitivefilter.core.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import com.sparrow.sensitivefilter.core.SensitiveMatch;
import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.time.Duration;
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
 * 格式类检测：命中即脱敏，业务编号不误杀。
 */
class PatternRuleTest {

    private static final PatternRule RULE = new PatternRule(allPatternsEnabled());

    static WordBank allPatternsEnabled() {
        return WordBank.of(1, Map.of(), Map.of(), Set.of(), Set.of(),
                Set.of(SensitiveType.PHONE, SensitiveType.ID_CARD, SensitiveType.EMAIL,
                        SensitiveType.BANK_CARD, SensitiveType.JWT, SensitiveType.PRIVATE_KEY));
    }

    static Stream<Arguments> cases() {
        return Stream.of(
                Arguments.of("手机号 13800138000", SensitiveType.PHONE),
                // 数字连续段前后可以接字母：正则的边界只看数字，段扫描必须保持一致
                Arguments.of("id13800138000x", SensitiveType.PHONE),
                Arguments.of("身份证 11010519491231002X", SensitiveType.ID_CARD),
                Arguments.of("ref11010519491231002Xend", SensitiveType.ID_CARD),
                Arguments.of("11010519491231002x", SensitiveType.ID_CARD),
                Arguments.of("邮箱 user@example.com", SensitiveType.EMAIL),
                Arguments.of("卡号 4111111111111111", SensitiveType.BANK_CARD),
                Arguments.of("card4111111111111111ok", SensitiveType.BANK_CARD),
                Arguments.of("token=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abc123", SensitiveType.JWT),
                Arguments.of("-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA\n-----END RSA PRIVATE KEY-----",
                        SensitiveType.PRIVATE_KEY));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("cases")
    @DisplayName("格式类：命中且类型正确")
    void detectsKnownFormats(String content, SensitiveType expectedType) {
        var matches = RULE.detect(content);

        assertThat(matches).isNotEmpty();
        assertThat(matches).allMatch(match -> match.type() == expectedType);
        // 只断言"非空 + 类型一致"时，把整行都标成敏感同样能通过：必须钉住命中数量与区间内容。
        // PEM 私钥块本身含空格与换行（头尾行），所以只对其它类型要求区间内不含空白。
        assertThat(matches).hasSize(1);
        SensitiveMatch match = matches.get(0);
        if (expectedType != SensitiveType.PRIVATE_KEY) {
            assertThat(content.substring(match.start(), match.end()))
                    .doesNotContain(" ")
                    .doesNotContain("\n");
        }
    }

    @Test
    @DisplayName("disabled-patterns 关掉的类型真的不检测：只验加载结果等于没验")
    void disabledPatternsReallyStopDetection() {
        WordBank withoutPhone = new WordBank(1, Map.of(), Map.of(), Map.of(), Set.of(), Set.of(),
                Set.of(SensitiveType.EMAIL, SensitiveType.JWT, SensitiveType.ID_CARD,
                        SensitiveType.BANK_CARD, SensitiveType.PRIVATE_KEY),
                false, Map.of(), Map.of());
        PatternRule rule = new PatternRule(withoutPhone);

        assertThat(rule.detect("手机号 13800138000")).isEmpty();
        assertThat(rule.detect("邮箱 user@example.com")).isNotEmpty();

        WordBank withoutPrivateKey = new WordBank(1, Map.of(), Map.of(), Map.of(), Set.of(), Set.of(),
                Set.of(SensitiveType.PHONE), false, Map.of(), Map.of());
        String pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA\n-----END RSA PRIVATE KEY-----";
        assertThat(new PatternRule(withoutPrivateKey).detect(pem)).isEmpty();
    }

    @Test
    @DisplayName("手机号第二位必须是 3-9：1 开头但第二位是 1/2 的号码不命中")
    void phoneSecondDigitBoundary() {
        assertThat(RULE.detect("12800138000")).isEmpty();
        assertThat(RULE.detect("11800138000")).isEmpty();
        assertThat(RULE.detect("13900138000")).isNotEmpty();
    }

    @Test
    @DisplayName("PEM 变体：无算法前缀、EC 头都命中；BEGIN 无 END（截断日志）不命中")
    void pemVariants() {
        assertThat(RULE.detect("-----BEGIN PRIVATE KEY-----\nMIIEow\n-----END PRIVATE KEY-----")).isNotEmpty();
        assertThat(RULE.detect("-----BEGIN EC PRIVATE KEY-----\nMIIEow\n-----END EC PRIVATE KEY-----"))
                .isNotEmpty();
        assertThat(RULE.detect("-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA")).isEmpty();
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("nonSensitiveCases")
    @DisplayName("格式类：业务编号、校验位错误、无效格式一律不命中")
    void ignoresNonSensitive(String content) {
        assertThat(RULE.detect(content)).isEmpty();
    }

    static Stream<Arguments> nonSensitiveCases() {
        return Stream.of(
                // 订单号：13 位数字但 Luhn 不通过
                Arguments.of("orderId=1234567890123"),
                // 校验位错误的身份证
                Arguments.of("身份证 110105194912310021"),
                // 手机号嵌在更长数字里：边界约束生效
                Arguments.of("138001380001234"),
                // 非邮箱
                Arguments.of("user@localhost"),
                // 普通长数字（16 位，Luhn 不通过）
                Arguments.of("2024010112345678"),
                // 20 位数字里含 Luhn 合法的 16 位前缀，但整段超长：不允许子串匹配
                Arguments.of("41111111111111110000"),
                // 18 位数字后面接 X：身份证不能从中间截断
                Arguments.of("123456789012345678X"),
                // 普通文本
                Arguments.of("服务启动成功"));
    }

    @Test
    @DisplayName("大量 eyJ 但点号不足时不得退化为 O(n²)：64KB 必须在 2 秒内返回")
    void jwtPreconditionKeepsLongEyJFast() {
        String input = "eyJ".repeat(64 * 1024 / 3);
        assertTimeout(Duration.ofSeconds(2), () -> assertThat(RULE.detect(input)).isEmpty());
    }

    @Test
    @DisplayName("Luhn 判定本身要可靠：测试用例依赖它，不允许它悄悄变成永远通过")
    void luhnRejectsNonBankNumbers() {
        assertThat(luhn("4111111111111111")).isTrue();
        assertThat(luhn("1234567890123")).isFalse();
        assertThat(luhn("2024010112345678")).isFalse();
    }

    @Test
    @DisplayName("身份证校验位判定本身要可靠")
    void idCardChecksum() {
        assertThat(idCard("11010519491231002X")).isTrue();
        assertThat(idCard("110105194912310021")).isFalse();
    }

    @Test
    @DisplayName("校验器按区间在原串上算：前后有别的内容时结果必须与整串一致")
    void validatorsWorkOnRangesInsideLargerText() {
        String text = "前缀4111111111111111后缀";

        assertThat(PatternValidators.passesLuhn(text, 2, 18)).isTrue();
        assertThat(PatternValidators.passesLuhn(text, 0, 18)).isFalse();
        assertThat(PatternValidators.isValidIdCard("xx11010519491231002Xyy", 2, 20)).isTrue();
    }

    private static boolean luhn(String number) {
        return PatternValidators.passesLuhn(number, 0, number.length());
    }

    private static boolean idCard(String id) {
        return PatternValidators.isValidIdCard(id, 0, id.length());
    }
}
