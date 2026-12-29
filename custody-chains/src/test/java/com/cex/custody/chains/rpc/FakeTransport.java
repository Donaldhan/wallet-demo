package com.cex.custody.chains.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 离线 JSON-RPC 夹具：按方法名预置响应，按调用顺序消费。
 * 只用于用例，不参与生产装配。
 */
final class FakeTransport implements JsonRpcTransport {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Map<String, Deque<Supplier<JsonNode>>> responses = new LinkedHashMap<>();
    private final List<String> calls = new ArrayList<>();
    private final List<List<Object>> params = new ArrayList<>();

    FakeTransport on(String method, String json) {
        return enqueue(method, () -> read(json));
    }

    FakeTransport failNext(String method, int code, String message) {
        return enqueue(method, () -> {
            throw new JsonRpcException(code, message, null);
        });
    }

    private FakeTransport enqueue(String method, Supplier<JsonNode> supplier) {
        responses.computeIfAbsent(method, key -> new ArrayDeque<>()).add(supplier);
        return this;
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new UncheckedIOException(new java.io.IOException(e));
        }
    }

    @Override
    public JsonNode call(String method, List<Object> arguments) {
        calls.add(method);
        params.add(List.copyOf(arguments));
        Deque<Supplier<JsonNode>> queue = responses.get(method);
        if (queue == null || queue.isEmpty()) {
            throw new AssertionError("用例未预置响应: " + method);
        }
        return queue.poll().get();
    }

    int count(String method) {
        return (int) calls.stream().filter(method::equals).count();
    }

    List<Object> paramsOf(String method) {
        for (int i = 0; i < calls.size(); i++) {
            if (calls.get(i).equals(method)) {
                return params.get(i);
            }
        }
        throw new AssertionError("未调用过: " + method);
    }

    List<Object> lastParamsOf(String method) {
        for (int i = calls.size() - 1; i >= 0; i--) {
            if (calls.get(i).equals(method)) {
                return params.get(i);
            }
        }
        throw new AssertionError("未调用过: " + method);
    }

    List<String> calls() {
        return List.copyOf(calls);
    }
}