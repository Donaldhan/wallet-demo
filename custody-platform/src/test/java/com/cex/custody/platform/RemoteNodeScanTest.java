package com.cex.custody.platform;

import com.cex.custody.chains.rpc.NodeConfig;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.StateMachines;
import com.cex.custody.platform.domain.Deposit;
import com.cex.custody.platform.domain.Wallet;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 平台侧节点替换验证：把 ETH 换成真实 JSON-RPC 节点（本地假节点），
 * 其余链仍用模拟节点，验证「扫描器 -> 充值域」在真实节点数据下仍然成立。
 */
class RemoteNodeScanTest {

    private static final BigInteger AMOUNT = new BigInteger("5000000000000000000");

    private HttpServer server;
    private Map<String, String> results;
    private CustodyEngine engine;

    @BeforeEach
    void setUp() throws IOException {
        results = new LinkedHashMap<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String method = body.replaceAll("(?s).*\"method\"\\s*:\\s*\"([^\"]+)\".*", "$1");
            String id = body.replaceAll("(?s).*\"id\"\\s*:\\s*(\\d+).*", "$1");
            String result = results.get(method);
            String response = result == null
                    ? "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":null}"
                    : "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + result + "}";
            byte[] payload = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        engine = new CustodyEngine(PlatformConfig.standalone(),
                Map.of(Chain.ETH, NodeConfig.remote(url)), Map.of(), message -> { });
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void depositIsIngestedFromRealNodeBlock() {
        Wallet deposit = engine.createDepositAddress(Chain.ETH, "U2001");

        results.put("eth_blockNumber", "\"0x1\"");
        results.put("eth_getBlockByNumber", block(deposit.address()));

        engine.scanOnce();

        assertEquals(1, engine.depositRepository().allOrders().size());
        Deposit.Order order = engine.depositRepository().allOrders().get(0);
        assertEquals(deposit.address(), order.toAddress());
        assertEquals(AMOUNT, order.amount());
        assertEquals(StateMachines.CONFIRMING, order.status(), "1 个确认后应进入确认中");
    }

    @Test
    void localMiningIsRejectedForRemoteChain() {
        CustodyException error = assertThrows(CustodyException.class,
                () -> engine.mine(Chain.ETH));
        assertEquals("NODE_NOT_MOCK", error.code());
    }

    private static String block(String depositAddress) {
        return """
                {"number":"0x1","hash":"0xblock1","parentHash":"0xparent","nonce":"0x0",
                 "sha3Uncles":"0x0","logsBloom":"0x0","transactionsRoot":"0x0","stateRoot":"0x0",
                 "receiptsRoot":"0x0","miner":"0x0","difficulty":"0x1","totalDifficulty":"0x1",
                 "extraData":"0x","size":"0x1","gasLimit":"0x1c9c380","gasUsed":"0x5208",
                 "timestamp":"0x1","uncles":[],
                 "transactions":[
                   {"hash":"0xdeposit","from":"0x%s","to":"%s","value":"0x4563918244f40000",
                    "blockNumber":"0x1","blockHash":"0xblock1","transactionIndex":"0x0",
                    "nonce":"0x1","gas":"0x5208","gasPrice":"0x1","input":"0x",
                    "v":"0x1b","r":"0x1","s":"0x1"}
                 ]}
                """.formatted("aa".repeat(20), depositAddress);
    }
}