package com.sparrow.sensitivefilter.core;

import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.util.Map;
import java.util.Set;

/**
 * 测试用词库。
 *
 * <p>字段名以<b>规范化后</b>的形态给出，因为词库加载器会统一规范化 ——
 * 测试里直接写原始大小写，等于绕过了加载器这条真实路径。
 */
final class TestWordBanks {

    private TestWordBanks() {
    }

    static WordBank standard() {
        return WordBank.of(
                1,
                Map.of(
                        SensitiveType.PASSWORD, Set.of("password", "passwd", "pwd", "dbpassword"),
                        SensitiveType.SECRET, Set.of("secret", "secretkey", "apikey", "accesskey", "privatekey"),
                        SensitiveType.TOKEN, Set.of("token", "accesstoken", "refreshtoken"),
                        SensitiveType.AUTH, Set.of("authorization", "credential"),
                        SensitiveType.SESSION, Set.of("cookie", "setcookie", "sessionid"),
                        SensitiveType.PERSON_NAME, Set.of("username", "姓名", "发件人")),
                Map.of(SensitiveType.PASSWORD, Set.of("密码"),
                        SensitiveType.PERSON_NAME, Set.of("姓名", "发件人")),
                Set.of(),
                Set.of("***", "******", "[redacted]"),
                Set.of());
    }
}
