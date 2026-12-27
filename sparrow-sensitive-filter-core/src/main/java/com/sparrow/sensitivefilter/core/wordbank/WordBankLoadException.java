package com.sparrow.sensitivefilter.core.wordbank;

import com.sparrow.sensitivefilter.core.SensitiveFilterException;

/**
 * 词库加载失败。
 *
 * <p>词库不可用是<b>启动期</b>失败：宁可服务起不来，也不要"词库没加载上但服务照常放行"。
 */
public class WordBankLoadException extends SensitiveFilterException {

    private static final long serialVersionUID = 1L;

    public WordBankLoadException(String message) {
        super(message);
    }

    public WordBankLoadException(String message, Throwable cause) {
        super(message, cause);
    }
}
