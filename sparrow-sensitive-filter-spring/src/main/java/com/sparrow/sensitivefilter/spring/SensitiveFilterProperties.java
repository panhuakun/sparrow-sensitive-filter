package com.sparrow.sensitivefilter.spring;

import com.sparrow.sensitivefilter.core.FallbackPolicy;
import com.sparrow.sensitivefilter.core.FilterOptions;
import com.sparrow.sensitivefilter.core.wordbank.WordBankLoader;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 组件配置。
 *
 * <p>用<b>构造器绑定</b>的 record：Spring Boot 4 已不再支持 public 字段直接绑定，
 * 构造器绑定同时保证"配置缺失即用默认值、配置非法即启动失败"两种行为都可预期。
 *
 * <p>包装类型（Boolean / Integer）而不是基本类型，是为了区分"没配"与"配成 false/0"：
 * 没配走默认值，配了就按配的执行。
 *
 * <p><b>词库位置是嵌套键 {@code wordbank.location}</b>，不是平铺的 {@code wordbank-location}。
 * 早期版本声明成平铺属性、而 application.yml 写的是嵌套形态 —— Relaxed Binding 不会把
 * {@code wordbank.location} 映射到 {@code wordbankLocation}，于是那行配置被<b>静默丢弃</b>，
 * 只是默认值恰好等于配置值才没暴露。配置键的层级必须由 record 结构本身定义，
 * 否则"改了配置没生效"这种问题永远查不出来。
 *
 * @param enabled     组件总开关
 * @param replacement 兜底替换串
 * @param maxLength   分块大小（单次扫描的最大字符数），超过它的输入自动分块
 * @param fallback    识别不确定时的兜底策略
 * @param wordbank    词库配置
 * @param detectors   各检测器开关
 */
// ignoreUnknownFields = false：拼错一个键（fallbck: BLOCK_RECORD）会被静默忽略、兜底策略悄悄回到
// 默认的 MARK_AND_PASS —— 与词库侧"未知键必须响亮失败"是同一条口径。
@ConfigurationProperties(prefix = "sparrow.sensitive-filter", ignoreUnknownFields = false)
public record SensitiveFilterProperties(
        Boolean enabled,
        String replacement,
        Integer maxLength,
        FallbackPolicy fallback,
        WordbankProperties wordbank,
        DetectorProperties detectors) {

    /**
     * 词库配置。
     *
     * @param location 词库位置（{@code classpath:} 或 {@code file:} 前缀）
     */
    public record WordbankProperties(String location) {

        public WordbankProperties {
            location = location == null || location.isBlank()
                    ? WordBankLoader.DEFAULT_CLASSPATH_LOCATION
                    : location;
        }
    }

    /**
     * 各检测器开关。
     *
     * <p>没有 {@code json} 开关：JSON 的 {@code "key":"value"} 与普通键值对共用同一套判定，
     * 关掉它并不会让 JSON 里的密码漏过去 —— 留一个"配了不生效"的键只会误导人。
     *
     * @param field   敏感字段名 / 键值对检测（含 JSON 形态）
     * @param pattern 格式类检测
     * @param context 邻近（提示词 + 邻近值）检测
     */
    public record DetectorProperties(Boolean field, Boolean pattern, Boolean context) {

        public DetectorProperties {
            field = field == null ? Boolean.TRUE : field;
            pattern = pattern == null ? Boolean.TRUE : pattern;
            context = context == null ? Boolean.TRUE : context;
        }
    }

    public SensitiveFilterProperties {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        replacement = replacement == null ? FilterOptions.DEFAULT_REPLACEMENT : replacement;
        maxLength = maxLength == null ? FilterOptions.DEFAULT_MAX_LENGTH : maxLength;
        fallback = fallback == null ? FallbackPolicy.MARK_AND_PASS : fallback;
        wordbank = wordbank == null ? new WordbankProperties(null) : wordbank;
        detectors = detectors == null ? new DetectorProperties(null, null, null) : detectors;
    }

}
