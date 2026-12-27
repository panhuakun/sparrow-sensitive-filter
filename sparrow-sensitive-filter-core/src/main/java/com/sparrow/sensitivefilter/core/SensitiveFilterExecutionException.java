package com.sparrow.sensitivefilter.core;

/**
 * 过滤执行失败：检测器异常、命中区间非法、词库不可用等。
 *
 * <p>这类异常一律<b>中止</b>调用方的处理流程，绝不允许降级成"返回原文"——
 * 那等于把"过滤失败"变成"静默放行"，正是本组件要消灭的行为。
 */
public class SensitiveFilterExecutionException extends SensitiveFilterException {

    private static final long serialVersionUID = 1L;

    public SensitiveFilterExecutionException(String message) {
        super(message);
    }

    public SensitiveFilterExecutionException(String message, Throwable cause) {
        super(message, cause);
    }
}
