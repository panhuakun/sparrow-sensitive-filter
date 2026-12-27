package com.sparrow.sensitivefilter.core;

/**
 * 过滤相关异常的基类。
 *
 * <p>异常消息<b>不得</b>拼接原始输入、命中片段或敏感值：异常会被日志、监控、告警带出去，
 * 那里往往没有脱敏管线。
 */
public class SensitiveFilterException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SensitiveFilterException(String message) {
        super(message);
    }

    public SensitiveFilterException(String message, Throwable cause) {
        super(message, cause);
    }
}
