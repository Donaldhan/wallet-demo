package com.cex.custody.chains.rpc;

import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.core.chain.ChainScanner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.http.HttpService;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * EVM 节点实现用例：本地起一个 JSON-RPC 假节点，web3j 真实走 HTTP。
 * 这样既能覆盖 web3j 的反序列化行为，又不需要真实链。
 */
class EvmJsonRpcNodeTest {

    private static final String USDT = "0xdAC17F958D2ee523a2206206994597C13D831ec7";
    private static final String DEPOSIT = "0x00000000000000000000000000000000000000bb";

    private FakeEvmRpc rpc;
    private EvmJsonRpcNode node;

    @BeforeEach
    void setUp() throws IOException {
        rpc = new FakeEvmRpc();
        node = new EvmJsonRpcNode(Web3j.build(new HttpService(rpc.url())),
                new TokenAssets(Map.of(USDT, "USDT")));
    }

    @AfterEach
    void tearDown() {
        rpc.close();
    }

    @Test
    void broadcastReturnsNodeHash() {
        rpc.on("eth_sendRawTransaction", "\"0xabc123\"");

        assertEquals("0xabc123", node.broadcast(new byte[]{0x01, 0x02, 0x03}));
        assertTrue(rpc.lastRequest("eth_sendRawTransaction").path("params").get(0).asText()
                .startsWith("0x010203"));
    }

    @Test
    void pendingReceiptIsZeroConfirmationsNotMissing() {
        rpc.on("eth_getTransactionReceipt", "null");

        ChainRpc.TxStatus status = node.status("0xdead");

        assertTrue(status.found(), "已提交未出块不能判定为节点不认识");
        assertEquals(0, status.confirmations());
        assertFalse(status.reverted());
    }

    @Test
    void confirmedReceiptComputesConfirmationsFromLatestBlock() {
        rpc.on("eth_getTransactionReceipt", receipt("0xa", "0x1"));
        rpc.on("eth_blockNumber", "\"0xc\"");

        ChainRpc.TxStatus status = node.status("0xdead");

        assertTrue(status.found());
        assertEquals(3, status.confirmations());
        assertEquals(10L, status.blockHeight());
        assertEquals("0xblockhash", status.blockHash());
        assertFalse(status.reverted());
    }

    @Test
    void revertedReceiptIsMarkedOnChainFailure() {
        rpc.on("eth_getTransactionReceipt", receipt("0xa", "0x0"));
        rpc.on("eth_blockNumber", "\"0xa\"");

        ChainRpc.TxStatus status = node.status("0xdead");

        assertTrue(status.found());
        assertTrue(status.reverted());
    }

    @Test
    void nativeBalanceIsReadDirectly() {
        rpc.on("eth_getBalance", "\"0xde0b6b3a7640000\"");

        assertEquals(new BigInteger("1000000000000000000"), node.balance("0xfrom", null));
    }

    @Test
    void erc20BalanceUsesBalanceOfSelector() {
        rpc.on("eth_call",
                "\"0x00000000000000000000000000000000000000000000000000000000000f4240\"");

        String owner = "0x" + "aa".repeat(20);
        assertEquals(BigInteger.valueOf(1_000_000), node.balance(owner, USDT));
        JsonNode call = rpc.lastRequest("eth_call").path("params").get(0);
        assertTrue(call.path("data").asText().equals("0x70a08231" + "0".repeat(24) + "aa".repeat(20)));
    }

    @Test
    void scanBlockExtractsNativeTransfersAndErc20Logs() {
        rpc.on("eth_getBlockByNumber", block());
        rpc.on("eth_getLogs", transferLogs());

        List<ChainScanner.RawChainEvent> events = node.scanBlock(10);

        assertEquals(2, events.size());

        ChainScanner.RawChainEvent nativeTransfer = events.get(0);
        assertEquals("0xtx1", nativeTransfer.txHash());
        assertEquals("0xfrom", nativeTransfer.fromAddress());
        assertEquals("0xto", nativeTransfer.toAddress());
        assertEquals(new BigInteger("1000000000000000000"), nativeTransfer.amount());
        assertEquals("ETH", nativeTransfer.assetCode());
        assertEquals(10L, nativeTransfer.blockHeight());

        ChainScanner.RawChainEvent tokenTransfer = events.get(1);
        assertEquals("0xtx2", tokenTransfer.txHash());
        assertEquals("0x" + "11".repeat(20), tokenTransfer.fromAddress());
        assertEquals("0x" + "bb".repeat(20), tokenTransfer.toAddress());
        assertEquals("USDT", tokenTransfer.assetCode());
        assertEquals(USDT, tokenTransfer.contractAddress());
        assertEquals(BigInteger.valueOf(1_000_000), tokenTransfer.amount());

        // 只扫描 chain_asset 中配置的合约，请求必须带上该合约地址
        JsonNode filter = rpc.lastRequest("eth_getLogs").path("params").get(0);
        assertEquals(1, filter.path("address").size());
        assertEquals(USDT, filter.path("address").get(0).asText());
    }

    // ------------------------------------------------------------ fixtures

    private static String receipt(String blockNumber, String status) {
        return """
                {"transactionHash":"0xdead","transactionIndex":"0x0","blockHash":"0xblockhash",
                 "blockNumber":"%s","from":"0xfrom","to":"0xto","cumulativeGasUsed":"0x5208",
                 "gasUsed":"0x5208","contractAddress":null,"logs":[],"logsBloom":"0x0",
                 "status":"%s","effectiveGasPrice":"0x1"}
                """.formatted(blockNumber, status);
    }

    private static String block() {
        return """
                {"number":"0xa","hash":"0xblockhash","parentHash":"0xparent","nonce":"0x0",
                 "sha3Uncles":"0x0","logsBloom":"0x0","transactionsRoot":"0x0","stateRoot":"0x0",
                 "receiptsRoot":"0x0","miner":"0x0","difficulty":"0x1","totalDifficulty":"0x1",
                 "extraData":"0x","size":"0x1","gasLimit":"0x1c9c380","gasUsed":"0x5208",
                 "timestamp":"0x1","uncles":[],
                 "transactions":[
                   {"hash":"0xtx1","from":"0xfrom","to":"0xto","value":"0xde0b6b3a7640000",
                    "blockNumber":"0xa","blockHash":"0xblockhash","transactionIndex":"0x0",
                    "nonce":"0x1","gas":"0x5208","gasPrice":"0x1","input":"0x",
                    "v":"0x1b","r":"0x1","s":"0x1"},
                   {"hash":"0xtx2","from":"0xfrom","to":"0xdac17f958d2ee523a2206206994597c13d831ec7",
                    "value":"0x0","blockNumber":"0xa","blockHash":"0xblockhash",
                    "transactionIndex":"0x1","nonce":"0x2","gas":"0xc350","gasPrice":"0x1",
                    "input":"0xa9059cbb","v":"0x1b","r":"0x1","s":"0x1"}
                 ]}
                """;
    }

    private static String transferLogs() {
        String fromTopic = "0x" + "0".repeat(24) + "11".repeat(20);
        String toTopic = "0x" + "0".repeat(24) + "bb".repeat(20);
        return """
                [{"address":"%s",
                  "topics":["%s","%s","%s"],
                  "data":"0x00000000000000000000000000000000000000000000000000000000000f4240",
                  "blockNumber":"0xa","transactionHash":"0xtx2","transactionIndex":"0x1",
                  "blockHash":"0xblockhash","logIndex":"0x0","removed":false}]
                """.formatted(USDT, EvmJsonRpcNode.TRANSFER_TOPIC, fromTopic, toTopic);
    }

    /** 最小 JSON-RPC 假节点：按方法名返回预置 result，并记录请求体 */
    private static final class FakeEvmRpc implements AutoCloseable {

        private final ObjectMapper mapper = new ObjectMapper();
        private final Map<String, String> results = new LinkedHashMap<>();
        private final List<JsonNode> requests = Collections.synchronizedList(new ArrayList<>());
        private final HttpServer server;

        FakeEvmRpc() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8);
                JsonNode request = mapper.readTree(body);
                requests.add(request);
                String method = request.path("method").asText();
                String id = request.path("id").asText();
                String result = results.get(method);
                String response = result == null
                        ? "{\"jsonrpc\":\"2.0\",\"id\":" + id
                        + ",\"error\":{\"code\":-32601,\"message\":\"method not found: " + method + "\"}}"
                        : "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + result + "}";
                byte[] payload = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, payload.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(payload);
                }
            });
            server.start();
        }

        synchronized FakeEvmRpc on(String method, String resultJson) {
            results.put(method, resultJson);
            return this;
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        JsonNode lastRequest(String method) {
            synchronized (requests) {
                for (int i = requests.size() - 1; i >= 0; i--) {
                    if (method.equals(requests.get(i).path("method").asText())) {
                        return requests.get(i);
                    }
                }
            }
            throw new AssertionError("未收到请求: " + method);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}