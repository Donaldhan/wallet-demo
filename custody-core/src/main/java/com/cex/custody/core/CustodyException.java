package com.cex.custody.core;

/**
 * 统一业务异常：带机器可读错误码，便于审计与接口返回。
 */
public class CustodyException extends RuntimeException {

    private final String code;

    public CustodyException(String code, String message) {
        super(message);
        this.code = code;
    }

    public CustodyException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }

    @Override
    public String toString() {
        return code + ": " + getMessage();
    }
}