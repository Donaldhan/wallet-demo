package com.cex.custody.chains.rpc;

import com.cex.custody.core.CustodyException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于 java.net.http 的 JSON-RPC 传输。
 *
 * 关键约定：
 *   - 浮点数统一按 BigDecimal 解析，避免 BTC 8 位小数在 double 上丢精度
 *   - 只有网络异常 / HTTP 5xx 才重试，指数退避；JSON-RPC error 属于节点明确拒绝，直接抛出
 *   - 每次调用自增 id，便于在节点日志侧对齐
 *   - 认证方式：user/password 走 Basic；apiKey 走 header，header 为 Authorization 时自动加 Bearer
 */
public final class HttpJsonRpcTransport implements JsonRpcTransport {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);

    private final NodeConfig config;
    private final HttpClient client;
    private final URI uri;
    private final AtomicLong sequence = new AtomicLong();

    public HttpJsonRpcTransport(NodeConfig config) {
        this(config, HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(config.timeoutMs()))
                .build());
    }

    public HttpJsonRpcTransport(NodeConfig config, HttpClient client) {
        if (!config.isRemote()) {
            throw new IllegalArgumentException("mock 模式不使用 HTTP 传输");
        }
        this.config = config;
        this.client = client;
        this.uri = URI.create(config.url());
    }

    @Override
    public JsonNode call(String method, List<Object> params) {
        IOException lastNetworkError = null;
        for (int attempt = 0; attempt <= config.retries(); attempt++) {
            try {
                return callOnce(method, params);
            } catch (IOException e) {
                lastNetworkError = e;
                if (attempt < config.retries()) {
                    sleep(backoffMillis(attempt));
                }
            }
        }
        throw new CustodyException("RPC_UNAVAILABLE",
                "节点不可用 " + uri + " method=" + method + ": " + lastNetworkError.getMessage());
    }

    private JsonNode callOnce(String method, List<Object> params) throws IOException {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("jsonrpc", "2.0");
        body.put("id", sequence.incrementAndGet());
        body.put("method", method);
        body.set("params", MAPPER.valueToTree(params));

        HttpRequest request = requestBuilder()
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CustodyException("RPC_INTERRUPTED", "节点调用被中断: " + method);
        }

        int status = response.statusCode();
        if (status >= 500) {
            // 5xx 视为节点暂时不可用，交给上层重试
            throw new IOException("HTTP " + status);
        }
        if (status >= 400) {
            throw new CustodyException("RPC_HTTP_ERROR",
                    "节点返回 HTTP " + status + ": " + abbreviate(response.body()));
        }

        JsonNode root = MAPPER.readTree(response.body());
        JsonNode error = root.path("error");
        if (!error.isMissingNode() && !error.isNull()) {
            throw new JsonRpcException(error.path("code").asInt(-32000),
                    error.path("message").asText(""), error.path("data"));
        }
        JsonNode result = root.path("result");
        return result.isMissingNode() ? NullNode.getInstance() : result;
    }

    private HttpRequest.Builder requestBuilder() {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(config.timeoutMs()))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        if (config.user() != null) {
            String raw = config.user() + ":" + (config.password() == null ? "" : config.password());
            builder.header("Authorization", "Basic "
                    + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8)));
        } else if (config.apiKey() != null) {
            String value = "Authorization".equalsIgnoreCase(config.apiKeyHeader())
                    ? "Bearer " + config.apiKey()
                    : config.apiKey();
            builder.header(config.apiKeyHeader(), value);
        }
        return builder;
    }

    private static long backoffMillis(int attempt) {
        return Math.min(2_000L, 100L * (1L << attempt));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CustodyException("RPC_INTERRUPTED", "节点重试等待被中断");
        }
    }

    private static String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= 200 ? body : body.substring(0, 200) + "...";
    }
}