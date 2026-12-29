package com.cex.custody.chains.rpc;

import com.cex.custody.core.CustodyException;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JSON-RPC 传输层用例：认证头、重试策略、错误语义。
 * 用本地 HttpServer 模拟节点，不访问外网。
 */
class HttpJsonRpcTransportTest {

    private HttpServer server;
    private final List<String> authorization = new CopyOnWriteArrayList<>();
    private final AtomicInteger remainingFailures = new AtomicInteger();
    private volatile String responseBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":null}";
    private volatile int forcedStatus = 200;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            authorization.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            exchange.getRequestBody().readAllBytes();
            String body;
            int status;
            if (remainingFailures.getAndDecrement() > 0) {
                status = 500;
                body = "node unavailable";
            } else {
                status = forcedStatus;
                body = responseBody;
            }
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void sendsBasicAuthAndReturnsResultNode() {
        responseBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"height\":100}}";
        JsonRpcTransport transport = new HttpJsonRpcTransport(
                NodeConfig.remote(url()).withAuth("rpcuser", "rpcpass"));

        JsonNode result = transport.call("getblockcount", List.of());

        assertEquals(100, result.path("height").asInt());
        String expected = "Basic " + Base64.getEncoder()
                .encodeToString("rpcuser:rpcpass".getBytes(StandardCharsets.UTF_8));
        assertEquals(expected, authorization.get(0));
    }

    @Test
    void apiKeyOnAuthorizationHeaderUsesBearerPrefix() {
        responseBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":1}";
        JsonRpcTransport transport = new HttpJsonRpcTransport(
                NodeConfig.remote(url()).withApiKey("secret-key", "Authorization"));

        transport.call("getSlot", List.of());

        assertEquals("Bearer secret-key", authorization.get(0));
    }

    @Test
    void retriesOnServerErrorThenSucceeds() {
        remainingFailures.set(1);
        responseBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":\"ok\"}";
        JsonRpcTransport transport = new HttpJsonRpcTransport(
                new NodeConfig(NodeConfig.REMOTE, url(), null, null, null, null, 2_000, 1,
                        BitcoinCoreNode.BALANCE_SCAN));

        assertEquals("ok", transport.call("getblockcount", List.of()).asText());
        assertEquals(2, authorization.size(), "500 后必须重试一次");
    }

    @Test
    void jsonRpcErrorIsNotRetried() {
        responseBody = "{\"jsonrpc\":\"2.0\",\"id\":1,"
                + "\"error\":{\"code\":-5,\"message\":\"No such mempool transaction\"}}";
        JsonRpcTransport transport = new HttpJsonRpcTransport(NodeConfig.remote(url()));

        JsonRpcException error = assertThrows(JsonRpcException.class,
                () -> transport.call("getrawtransaction", List.of("aa", true)));

        assertEquals(-5, error.code());
        assertEquals(1, authorization.size(), "节点明确拒绝不应重试");
    }

    @Test
    void http4xxBecomesCustodyException() {
        forcedStatus = 401;
        responseBody = "unauthorized";
        JsonRpcTransport transport = new HttpJsonRpcTransport(NodeConfig.remote(url()));

        CustodyException error = assertThrows(CustodyException.class,
                () -> transport.call("getblockcount", List.of()));

        assertEquals("RPC_HTTP_ERROR", error.code());
        assertTrue(error.getMessage().contains("401"));
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }
}