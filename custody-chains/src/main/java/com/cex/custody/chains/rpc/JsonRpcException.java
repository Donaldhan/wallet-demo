package com.cex.custody.chains.rpc;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 节点返回的 JSON-RPC error 对象。
 *
 * 与网络异常严格区分：本异常表示「节点收到了请求并明确拒绝」，
 * 例如交易已存在、交易不存在、余额不足、参数非法；这类错误不应被盲目重试。
 */
public class JsonRpcException extends RuntimeException {

    private final int code;
    private final transient JsonNode data;

    public JsonRpcException(int code, String message, JsonNode data) {
        super("JSON-RPC error " + code + ": " + message);
        this.code = code;
        this.data = data;
    }

    public int code() {
        return code;
    }

    public JsonNode data() {
        return data;
    }
}