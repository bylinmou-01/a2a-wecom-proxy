package com.example.a2awecom.a2a;

/** JSON-RPC error or transport error from the A2A server. */
public class A2aException extends RuntimeException {

    /** JSON-RPC error code, or null for transport errors. */
    private final Integer code;

    public A2aException(String message) {
        this(message, null, null);
    }

    public A2aException(String message, Integer code) {
        this(message, code, null);
    }

    public A2aException(String message, Integer code, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Integer getCode() {
        return code;
    }
}
