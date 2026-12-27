package com.sparrow.sensitivefilter.core.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 字段名匹配：全名相等 → 末位词相等 → 中文后缀，三条规则与豁免、长度上限的键空间。
 *
 * <p>这条路径此前几乎没有直接测试：中文后缀与 {@code exempt-names} 都是"功能可用但零保护"，
 * 回归了 {@code mvn verify} 依然全绿。
 */
class FieldNameMatcherTest {

    private static WordBank wordBank() {
        return new WordBank(1,
                Map.of(
                        SensitiveType.PASSWORD, Set.of("password", "dbpassword", "密码"),
                        SensitiveType.SECRET, Set.of("apikey"),
                        SensitiveType.SESSION, Set.of("setcookie"),
                        SensitiveType.PERSON_NAME, Set.of("username"),
                        SensitiveType.CUSTOM, Set.of("workid", "userid", "usercode")),
                Map.of(),
                Map.of(),
                Set.of("authorization"),
                Set.of(),
                Set.of(),
                false,
                Map.of("set-cookie", 3),
                Map.of());
    }

    private static final FieldNameMatcher MATCHER = new FieldNameMatcher(wordBank());

    @Test
    @DisplayName("decide 与 match / valueLimit 必须同结果：合并调用不能改变任何判定")
    void decideMatchesSeparateCalls() {
        for (String key : new String[]{"password", "user_password", "dbPassword", "apiKey", "Hai-Api-Key",
                "user_name", "Hai-user-name", "set-cookie", "setCookie", "用户密码", "passwordHash",
                "orderId", "authorization"}) {
            FieldNameMatcher.KeyDecision decision = MATCHER.decide(key);

            assertThat(decision.type()).as("type of %s", key).isEqualTo(MATCHER.match(key));
            assertThat(decision.limit()).as("limit of %s", key).isEqualTo(MATCHER.valueLimit(key));
        }
    }

    @Test
    @DisplayName("末尾词序列相等：多词词条命中带前缀/中划线拆分的键名（Hai-Api-Key → apiKey）")
    void matchesTrailingTokenSequence() {
        assertThat(MATCHER.match("Hai-Api-Key")).isEqualTo(SensitiveType.SECRET);
        assertThat(MATCHER.match("X-Api-Key")).isEqualTo(SensitiveType.SECRET);
        assertThat(MATCHER.match("someApiKey")).isEqualTo(SensitiveType.SECRET);
        assertThat(MATCHER.match("Hai-user-name")).isEqualTo(SensitiveType.PERSON_NAME);
        assertThat(MATCHER.match("user_name")).isEqualTo(SensitiveType.PERSON_NAME);
        assertThat(MATCHER.match("user.name")).isEqualTo(SensitiveType.PERSON_NAME);
        // 不把单个 key / name 当敏感词根，也不做任意包含匹配
        assertThat(MATCHER.match("key")).isNull();
        assertThat(MATCHER.match("name")).isNull();
        assertThat(MATCHER.match("monkey")).isNull();
        assertThat(MATCHER.match("usernamePolicy")).isNull();
        assertThat(MATCHER.match("user_name_file")).isNull();
        // 用户 / 工号标识：全名、末位词、末尾词序列三条路径
        assertThat(MATCHER.match("work.id")).isEqualTo(SensitiveType.CUSTOM);
        assertThat(MATCHER.match("workId")).isEqualTo(SensitiveType.CUSTOM);
        assertThat(MATCHER.match("work_id")).isEqualTo(SensitiveType.CUSTOM);
        assertThat(MATCHER.match("user.id")).isEqualTo(SensitiveType.CUSTOM);
        assertThat(MATCHER.match("userId")).isEqualTo(SensitiveType.CUSTOM);
        assertThat(MATCHER.match("Hai-user-code")).isEqualTo(SensitiveType.CUSTOM);
        assertThat(MATCHER.match("userCode")).isEqualTo(SensitiveType.CUSTOM);
        assertThat(MATCHER.match("user.code")).isEqualTo(SensitiveType.CUSTOM);
        // 单个 id / code 不当敏感词根
        assertThat(MATCHER.match("id")).isNull();
        assertThat(MATCHER.match("code")).isNull();
        assertThat(MATCHER.match("order.id")).isNull();
        assertThat(MATCHER.match("Hai-code")).isNull();
        assertThat(MATCHER.match("workWindow")).isNull();
    }

    @Test
    @DisplayName("中文后缀：末位词是纯中文时允许以词条结尾（用户密码 → 密码）")
    void matchesChineseSuffix() {
        assertThat(MATCHER.match("密码")).isEqualTo(SensitiveType.PASSWORD);
        assertThat(MATCHER.match("用户密码")).isEqualTo(SensitiveType.PASSWORD);
        assertThat(MATCHER.match("登录用户密码")).isEqualTo(SensitiveType.PASSWORD);
        // 纯中文末位词才开放后缀匹配；末位词含英文时退化为末位词相等，hash 不是密码
        assertThat(MATCHER.match("用户密码Hash")).isNull();
        assertThat(MATCHER.match("密码错误")).isNull();
    }

    @Test
    @DisplayName("不做任意包含匹配：passwordHash / passwordPolicy 不是密码")
    void doesNotMatchArbitrarySubstring() {
        assertThat(MATCHER.match("passwordHash")).isNull();
        assertThat(MATCHER.match("passwordPolicy")).isNull();
        assertThat(MATCHER.match("mypassword")).isNull();
    }

    @Test
    @DisplayName("exempt-names 优先于一切敏感判定，且不传染给别的键")
    void exemptFieldNamesWin() {
        assertThat(MATCHER.match("authorization")).isNull();
        assertThat(MATCHER.match("Authorization")).isNull();
        assertThat(MATCHER.match("user_authorization")).isNull();
        // 豁免只影响这个词条
        assertThat(MATCHER.match("password")).isEqualTo(SensitiveType.PASSWORD);
    }

    @Test
    @DisplayName("长度上限与字段名匹配同一个键空间：分隔符写法不同不影响上限")
    void valueLimitUsesNormalizedKeySpace() {
        assertThat(MATCHER.valueLimit("set-cookie")).isEqualTo(3);
        assertThat(MATCHER.valueLimit("setCookie")).isEqualTo(3);
        assertThat(MATCHER.valueLimit("set_cookie")).isEqualTo(3);
        assertThat(MATCHER.valueLimit("SET-COOKIE")).isEqualTo(3);
        assertThat(MATCHER.valueLimit("password")).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    @DisplayName("空键与空白键不命中，也不抛异常")
    void blankKeysAreIgnored() {
        assertThat(MATCHER.match(null)).isNull();
        assertThat(MATCHER.match("")).isNull();
        assertThat(MATCHER.match("   ")).isNull();
        assertThat(MATCHER.valueLimit(null)).isEqualTo(Integer.MAX_VALUE);
    }
}
