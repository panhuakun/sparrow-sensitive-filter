package com.sparrow.sensitivefilter.core;

/**
 * 敏感内容类型。
 *
 * <p>类型同时承担两个职责：给调用方一个粗粒度的统计口径，以及在多个规则命中同一区域时提供
 * 确定性的取舍依据。因此类型自带 {@link #priority()}，<b>不依赖枚举声明顺序</b> ——
 * 声明顺序一旦被后人调整，合并结果就会静默改变。
 */
public enum SensitiveType {

    /** 私钥 / 证书私钥（PEM 块）。等级最高：泄露即等于身份泄露。 */
    PRIVATE_KEY(100),
    /** 口令 / 密码。 */
    PASSWORD(95),
    /** 密钥 / 凭据（secret、apiKey、accessKey 等）。 */
    SECRET(90),
    /** 令牌（token、accessToken、refreshToken、JWT）。 */
    TOKEN(85),
    /** JWT（结构上可识别但语义上是令牌，单独成类型便于统计口径清晰）。 */
    JWT(83),
    /** 认证头（authorization、credential）。 */
    AUTH(80),
    /** 会话标识（cookie、sessionId）。 */
    SESSION(75),
    /** 手机号。 */
    PHONE(60),
    /** 身份证号。 */
    ID_CARD(55),
    /** 银行卡号。 */
    BANK_CARD(50),
    /** 电子邮箱。 */
    EMAIL(45),
    /**
     * 人名（中文姓名提示词后的 2~4 个汉字、邮箱显示名）。
     *
     * <p>等级低于邮箱、高于自定义类型：人名属于个人信息，但不应盖过凭据 / 证件类判定。
     */
    PERSON_NAME(40),
    /** 业务自定义类型。等级最低：自定义规则不应盖过内置规则的类型判定。 */
    CUSTOM(10);

    private final int priority;

    SensitiveType(int priority) {
        this.priority = priority;
    }

    /**
     * 合并冲突时的类型优先级，数值越大越优先。
     *
     * @return 优先级
     */
    public int priority() {
        return priority;
    }
}
