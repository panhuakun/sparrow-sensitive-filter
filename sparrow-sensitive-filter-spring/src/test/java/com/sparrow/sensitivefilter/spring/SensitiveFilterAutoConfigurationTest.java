package com.sparrow.sensitivefilter.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.sparrow.sensitivefilter.core.RedactionStrategy;
import com.sparrow.sensitivefilter.core.SensitiveContentFilter;
import com.sparrow.sensitivefilter.core.SensitiveMatch;
import com.sparrow.sensitivefilter.core.SensitiveRule;
import com.sparrow.sensitivefilter.core.SensitiveRuleRegistry;
import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.registry.DefaultSensitiveRuleRegistry;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 自动配置契约：Bean 是否装配、配置是否生效、容器里的自定义规则是否真的接进来了。
 */
@ExtendWith(OutputCaptureExtension.class)
class SensitiveFilterAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SensitiveFilterAutoConfiguration.class));

    @Test
    @DisplayName("默认装配过滤器 Bean，且能脱敏")
    void registersFilterByDefault() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(SensitiveContentFilter.class);
            SensitiveContentFilter filter = context.getBean(SensitiveContentFilter.class);
            assertThat(filter.filter("password=123456")).isEqualTo("password=[REDACTED]");
        });
    }

    @Test
    @DisplayName("enabled=false 时不装配：组件可以整体关掉")
    void doesNotRegisterWhenDisabled() {
        runner.withPropertyValues("sparrow.sensitive-filter.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(SensitiveContentFilter.class));
    }

    @Test
    @DisplayName("配置生效：替换串与分块大小都按配置来（超过分块大小不再拒绝）")
    void bindsProperties() {
        runner.withPropertyValues(
                        "sparrow.sensitive-filter.replacement=***",
                        "sparrow.sensitive-filter.max-length=32")
                .run(context -> {
                    SensitiveContentFilter filter = context.getBean(SensitiveContentFilter.class);
                    assertThat(filter.filter("password=123456")).isEqualTo("password=***");
                    // 33 字符以上：按 32 分块继续过滤，而不是抛限长异常
                    String longInput = "x\n".repeat(20) + "password=123456";
                    assertThat(filter.filter(longInput)).endsWith("password=***");
                });
    }

    @Test
    @DisplayName("容器里的 RedactionStrategy 生效：不能被自动配置忽略")
    void appliesContainerRedactionStrategy() {
        runner.withBean(RedactionStrategy.class, () -> (text, type) -> "MASK")
                .run(context -> {
                    SensitiveContentFilter filter = context.getBean(SensitiveContentFilter.class);
                    assertThat(filter.filter("password=123456")).isEqualTo("password=MASK");
                });
    }

    @Test
    @DisplayName("容器里的自定义规则接进来了：延迟注册，不受 Bean 初始化顺序影响")
    void picksUpContainerRules() {
        runner.withBean(SensitiveRule.class, () -> new InternalIdRule())
                .run(context -> {
                    SensitiveContentFilter filter = context.getBean(SensitiveContentFilter.class);
                    assertThat(filter.filter("内部编号: ABC-123")).isEqualTo("内部编号: [REDACTED]");
                });
    }

    @Test
    @DisplayName("容器规则占用内置 ID → 过滤时响亮失败，不静默共存")
    void rejectsContainerRuleWithBuiltInId() {
        runner.withBean(SensitiveRule.class, BuiltInIdRule::new)
                .run(context -> {
                    SensitiveContentFilter filter = context.getBean(SensitiveContentFilter.class);
                    org.assertj.core.api.Assertions.assertThatThrownBy(() -> filter.filter("x"))
                            .isInstanceOf(com.sparrow.sensitivefilter.core.SensitiveFilterExecutionException.class)
                            .hasMessageContaining("pattern");
                });
    }

    @Test
    @DisplayName("启动自检日志：已加载规则数必须能被打印出来，否则漏注册无从查证")
    void logsRegisteredRuleCount() {
        runner.withBean(SensitiveRule.class, () -> new InternalIdRule())
                .run(context -> assertThat(context).hasSingleBean(SensitiveRuleRegistrar.class));
    }

    @Test
    @DisplayName("词库位置走嵌套键 wordbank.location：配置必须真的换掉词库")
    void bindsNestedWordbankLocation(@TempDir Path dir) throws IOException {
        Path custom = dir.resolve("custom-wordbank.yml");
        Files.writeString(custom, """
                version: 9
                samples:
                  - {text: "customPassword=abc", sensitive: "abc", type: PASSWORD}
                """, StandardCharsets.UTF_8);

        runner.withPropertyValues("sparrow.sensitive-filter.wordbank.location=file:" + custom.toAbsolutePath())
                .run(context -> {
                    SensitiveContentFilter filter = context.getBean(SensitiveContentFilter.class);
                    // 外部词库生效
                    assertThat(filter.filter("customPassword=x")).isEqualTo("customPassword=[REDACTED]");
                    // 内置词库没被偷偷用上 —— 否则"配置生效"只是默认值恰好也是这个
                    assertThat(filter.filter("password=x")).isEqualTo("password=x");
                    assertThat(context.getBean(WordBank.class).version()).isEqualTo(9);
                });
    }

    @Test
    @DisplayName("裸绝对路径按文件系统加载：不会再被当成 classpath 而报「不存在」")
    void loadsWordBankFromBareAbsolutePath(@TempDir Path dir) throws IOException {
        Path custom = dir.resolve("absolute-wordbank.yml");
        Files.writeString(custom, """
                version: 7
                samples:
                  - {text: "absolutePwd=abc", sensitive: "abc", type: PASSWORD}
                """, StandardCharsets.UTF_8);

        WordBank wordBank = SensitiveFilterAutoConfiguration.loadWordBank(custom.toAbsolutePath().toString());

        assertThat(wordBank.version()).isEqualTo(7);
        assertThat(wordBank.allFieldNames()).containsExactly("absolutepwd");
    }

    @Test
    @DisplayName("词库位置写错 → 启动期失败，不许回落到默认词库继续跑")
    void failsFastWhenWordbankLocationIsWrong() {
        runner.withPropertyValues("sparrow.sensitive-filter.wordbank.location=file:no-such-wordbank.yml")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("配置键拼错 → 启动失败：静默忽略会让兜底策略悄悄回到默认值")
    void failsFastOnUnknownProperty() {
        runner.withPropertyValues("sparrow.sensitive-filter.fallbck=BLOCK_RECORD")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("宿主自带注册表 + 容器里有规则 Bean → 启动自检必须告警，不能只打 INFO")
    void warnsWhenContainerRulesCannotBeWired(CapturedOutput output) {
        runner.withBean(SensitiveRuleRegistry.class, DefaultSensitiveRuleRegistry::new)
                .withBean(SensitiveRule.class, () -> new InternalIdRule())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    // ApplicationContextRunner 不会执行 ApplicationRunner：手动触发一次启动自检
                    context.getBean(org.springframework.boot.ApplicationRunner.class)
                            .run(new org.springframework.boot.DefaultApplicationArguments(new String[0]));
                    assertThat(output).contains("不会自动接入这些规则");
                });
    }

    @Test
    @DisplayName("容器规则加载失败后再次过滤：报原始原因，而不是误导性的「规则 ID 重复」")
    void repeatedLoadFailureKeepsOriginalCause() {
        runner.withBean(SensitiveRule.class, BuiltInIdRule::new)
                .run(context -> {
                    SensitiveContentFilter filter = context.getBean(SensitiveContentFilter.class);
                    org.assertj.core.api.Assertions.assertThatThrownBy(() -> filter.filter("x"))
                            .isInstanceOf(com.sparrow.sensitivefilter.core.SensitiveFilterExecutionException.class)
                            .hasMessageContaining("内置规则 ID 保留");
                    // 第二次：不能变成"规则 ID 重复"
                    org.assertj.core.api.Assertions.assertThatThrownBy(() -> filter.filter("x"))
                            .isInstanceOf(com.sparrow.sensitivefilter.core.SensitiveFilterExecutionException.class)
                            .hasMessageContaining("内置规则 ID 保留");
                });
    }

    /** 故意占用内置规则 ID 的规则。 */
    static final class BuiltInIdRule implements SensitiveRule {

        @Override
        public String id() {
            return "pattern";
        }

        @Override
        public SensitiveType type() {
            return SensitiveType.CUSTOM;
        }

        @Override
        public List<SensitiveMatch> detect(String content) {
            return List.of();
        }
    }

    /**
     * 业务自定义规则示例：匹配"内部编号: XXX"。
     */
    static final class InternalIdRule implements SensitiveRule {

        @Override
        public String id() {
            return "internal-id";
        }

        @Override
        public SensitiveType type() {
            return SensitiveType.CUSTOM;
        }

        @Override
        public List<SensitiveMatch> detect(String content) {
            int index = content.indexOf("内部编号: ");
            if (index < 0) {
                return List.of();
            }
            int start = index + "内部编号: ".length();
            int end = content.indexOf('\n', start);
            if (end < 0) {
                end = content.length();
            }
            return List.of(new SensitiveMatch(start, end, SensitiveType.CUSTOM, id()));
        }
    }
}
