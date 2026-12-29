package com.cex.custody.chains.rpc;

import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.core.chain.ChainScanner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Solana 节点实现用例：最终性语义、令牌余额并集、指令解析（含 CPI）、失败交易、跳过 slot。
 */
class SolanaJsonRpcNodeTest {

    private static final String MINT = "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB";
    private static final String SYSTEM = SolTransactionParser.SYSTEM_PROGRAM;
    private static final String TOKEN = SolTransactionParser.TOKEN_PROGRAM;

    private FakeTransport transport;
    private SolanaJsonRpcNode node;

    @BeforeEach
    void setUp() {
        transport = new FakeTransport();
        node = new SolanaJsonRpcNode(transport, new TokenAssets(Map.of(MINT, "USDT")));
    }

    // ------------------------------------------------------------ 广播与最终性

    @Test
    void broadcastSendsBase64Payload() {
        transport.on("sendTransaction", "\"5sig\"");

        String signature = node.broadcast(new byte[]{0x01, 0x02, 0x03});

        assertEquals("5sig", signature);
        assertEquals("AQID", transport.paramsOf("sendTransaction").get(0));
        assertTrue(String.valueOf(transport.paramsOf("sendTransaction").get(1)).contains("base64"));
    }

    @Test
    void finalizedStatusExposesFinalityInsteadOfSlotDelta() {
        transport.on("getSignatureStatuses", """
                {"value":[{"slot":249999990,"confirmations":null,"err":null,
                           "confirmationStatus":"finalized"}]}
                """);

        ChainRpc.TxStatus status = node.status("5sig");

        assertTrue(status.found());
        assertEquals(ChainRpc.Finality.FINALIZED, status.finality());
        assertEquals(0, status.confirmations(), "finalized 时节点返回 null，不得用 slot 差值伪造");
        assertEquals(249999990L, status.blockHeight());
        assertFalse(status.reverted());
    }

    @Test
    void confirmedWithZeroConfirmationsIsNotTreatedAsPending() {
        transport.on("getSignatureStatuses", """
                {"value":[{"slot":250000000,"confirmations":0,"err":null,
                           "confirmationStatus":"confirmed"}]}
                """);

        ChainRpc.TxStatus status = node.status("5sig");

        assertEquals(ChainRpc.Finality.CONFIRMED, status.finality());
        assertEquals(0, status.confirmations());
    }

    @Test
    void processedStatusIsExposedAsProcessed() {
        transport.on("getSignatureStatuses", """
                {"value":[{"slot":250000001,"confirmations":0,"err":null,
                           "confirmationStatus":"processed"}]}
                """);

        assertEquals(ChainRpc.Finality.PROCESSED, node.status("5sig").finality());
    }

    @Test
    void onChainErrorMapsToFailedFinality() {
        transport.on("getSignatureStatuses", """
                {"value":[{"slot":100,"confirmations":2,
                           "err":{"InstructionError":[0,{"Custom":1}]},
                           "confirmationStatus":"confirmed"}]}
                """);

        ChainRpc.TxStatus status = node.status("5sig");

        assertTrue(status.found());
        assertTrue(status.reverted());
        assertEquals(ChainRpc.Finality.FAILED, status.finality());
        assertEquals(2, status.confirmations());
    }

    @Test
    void unknownSignatureReturnsMinusOne() {
        transport.on("getSignatureStatuses", "{\"value\":[null]}");
        transport.on("getSignatureStatuses", "{\"value\":[null]}");

        assertEquals(-1, node.confirmations("5sig"));
        assertFalse(node.status("5sig").found());
    }

    // ------------------------------------------------------------ 余额

    @Test
    void nativeBalanceUsesFinalizedCommitment() {
        transport.on("getBalance", "{\"context\":{\"slot\":1},\"value\":5000}");

        assertEquals(BigInteger.valueOf(5_000), node.balance("owner", null));
        assertTrue(String.valueOf(transport.paramsOf("getBalance").get(1)).contains("finalized"));
    }

    @Test
    void tokenBalanceCoversTokenProgramAndToken2022() {
        transport.on("getTokenAccountsByOwner", """
                {"value":[{"account":{"data":{"parsed":{"info":{"mint":"%s",
                  "tokenAmount":{"amount":"1000"}}}}}}]}
                """.formatted(MINT));
        transport.on("getTokenAccountsByOwner", """
                {"value":[
                  {"account":{"data":{"parsed":{"info":{"mint":"%s",
                    "tokenAmount":{"amount":"500"}}}}}},
                  {"account":{"data":{"parsed":{"info":{"mint":"OtherMint",
                    "tokenAmount":{"amount":"999"}}}}}}
                ]}
                """.formatted(MINT));

        assertEquals(BigInteger.valueOf(1_500), node.balance("owner", MINT),
                "Token Program + Token-2022 都要统计，且只算目标 mint");
        assertEquals(2, transport.count("getTokenAccountsByOwner"));
        assertTrue(String.valueOf(transport.paramsOf("getTokenAccountsByOwner").get(1))
                .contains(MINT));
        assertTrue(String.valueOf(transport.lastParamsOf("getTokenAccountsByOwner").get(1))
                .contains(SolTransactionParser.TOKEN_2022_PROGRAM));
    }

    // ------------------------------------------------------------ 区块扫描

    @Test
    void scanBlockParsesInnerNativeAndSplTransfers() {
        transport.on("getBlock", blockWithInnerTransfers());

        List<ChainScanner.RawChainEvent> events = node.scanBlock(250000000);

        Object config = transport.paramsOf("getBlock").get(1);
        assertTrue(config instanceof Map, "getBlock 必须显式声明交易版本");
        assertEquals(0, ((Map<?, ?>) config).get("maxSupportedTransactionVersion"));

        assertEquals(2, events.size());

        ChainScanner.RawChainEvent nativeTransfer = events.get(0);
        assertEquals("sig-1", nativeTransfer.txHash());
        assertEquals("ALICE", nativeTransfer.fromAddress());
        assertEquals("BOB", nativeTransfer.toAddress());
        assertEquals(BigInteger.valueOf(1_500_000), nativeTransfer.amount());
        assertEquals("SOL", nativeTransfer.assetCode());
        assertTrue(nativeTransfer.rawPayload().contains("system.transfer"));

        ChainScanner.RawChainEvent tokenTransfer = events.get(1);
        assertEquals("CAROL", tokenTransfer.fromAddress(), "付款方由源 token account 的 owner 还原");
        assertEquals("DAVE", tokenTransfer.toAddress(), "收款方是 owner，不是 token account");
        assertEquals(BigInteger.valueOf(2_000_000), tokenTransfer.amount());
        assertEquals("USDT", tokenTransfer.assetCode());
        assertEquals(MINT, tokenTransfer.contractAddress());
        assertTrue(tokenTransfer.rawPayload().contains("spl-token.transferChecked"));
    }

    @Test
    void unexplainedPositiveDeltaHasNoFakeSender() {
        transport.on("getBlock", transaction(
                """
                {"instructions": [], "accountKeys": [{"pubkey": "ERIN"}, {"pubkey": "TA-ERIN"}]}
                """,
                """
                "preTokenBalances": [],
                "postTokenBalances": [
                  {"accountIndex": 1, "mint": "%s", "owner": "ERIN",
                   "uiTokenAmount": {"amount": "700"}}
                ]
                """.formatted(MINT)));

        List<ChainScanner.RawChainEvent> events = node.scanBlock(250000000);

        assertEquals(1, events.size());
        ChainScanner.RawChainEvent event = events.get(0);
        assertNull(event.fromAddress(), "余额变化不等于转账关系，不能猜测付款方");
        assertEquals("ERIN", event.toAddress());
        assertEquals(BigInteger.valueOf(700), event.amount());
        assertTrue(event.rawPayload().contains("spl-token.balance-delta"));
    }

    @Test
    void failedTransactionProducesNoEvents() {
        transport.on("getBlock", """
                {
                  "blockhash": "block-1",
                  "transactions": [
                    {
                      "transaction": {
                        "signatures": ["sig-failed"],
                        "message": {"instructions": [], "accountKeys": []}
                      },
                      "meta": {
                        "err": {"InstructionError": [0, {"Custom": 1}]},
                        "innerInstructions": [
                          {"index": 0, "instructions": [
                            {"programId": "%s",
                             "parsed": {"type": "transfer",
                                        "info": {"source": "ALICE", "destination": "BOB",
                                                 "lamports": 1000}}}
                          ]}
                        ],
                        "preTokenBalances": [], "postTokenBalances": []
                      }
                    }
                  ]
                }
                """.formatted(SYSTEM));

        assertTrue(node.scanBlock(250000000).isEmpty(), "失败交易不得产生转账事实");
    }

    @Test
    void closedTokenAccountIsNotReportedAsTransfer() {
        transport.on("getBlock", transaction(
                """
                {"instructions": [], "accountKeys": [{"pubkey": "FRANK"}, {"pubkey": "TA-FRANK"}]}
                """,
                """
                "preTokenBalances": [
                  {"accountIndex": 1, "mint": "%s", "owner": "FRANK",
                   "uiTokenAmount": {"amount": "100"}}
                ],
                "postTokenBalances": []
                """.formatted(MINT)));

        assertTrue(node.scanBlock(250000000).isEmpty(),
                "账户关闭只产生负向变化，不应伪造收款事件");
    }

    // ------------------------------------------------------------ 区块异常

    @Test
    void skippedSlotIsRepresentedWithoutBreakingCursor() {
        transport.failNext("getBlock", -32007,
                "Slot 100 was skipped, or missing due to ledger jump to recent snapshot");
        transport.failNext("getBlock", -32007,
                "Slot 100 was skipped, or missing due to ledger jump to recent snapshot");

        assertEquals("skipped:100", node.blockHash(100));
        assertTrue(node.scanBlock(100).isEmpty());
        assertEquals(2, transport.count("getBlock"));
    }

    @Test
    void unavailableBlockIsRetryableNotSkipped() {
        transport.failNext("getBlock", -32004, "Block not available for slot 100");

        CustodyException error = assertThrows(CustodyException.class, () -> node.blockHash(100));
        assertEquals("SOL_BLOCK_UNAVAILABLE", error.code());
    }

    @Test
    void latestHeightUsesFinalizedSlot() {
        transport.on("getSlot", "250000123");

        assertEquals(250000123L, node.latestHeight());
        assertTrue(String.valueOf(transport.paramsOf("getSlot").get(0)).contains("finalized"));
    }

    // ------------------------------------------------------------ fixtures

    private static String blockWithInnerTransfers() {
        return """
                {
                  "blockhash": "block-1",
                  "blockHeight": 250000000,
                  "transactions": [
                    {
                      "transaction": {
                        "signatures": ["sig-1"],
                        "message": {
                          "accountKeys": [
                            {"pubkey": "ALICE", "signer": true, "writable": true},
                            {"pubkey": "TA-CAROL", "signer": false, "writable": true},
                            {"pubkey": "TA-DAVE", "signer": false, "writable": true}
                          ],
                          "instructions": []
                        }
                      },
                      "meta": {
                        "err": null,
                        "innerInstructions": [
                          {"index": 0, "instructions": [
                            {"programId": "%s",
                             "parsed": {"type": "transfer",
                                        "info": {"source": "ALICE", "destination": "BOB",
                                                 "lamports": 1500000}}},
                            {"programId": "%s",
                             "parsed": {"type": "transferChecked",
                                        "info": {"source": "TA-CAROL", "destination": "TA-DAVE",
                                                 "authority": "CAROL", "mint": "%s",
                                                 "tokenAmount": {"amount": "2000000"}}}}
                          ]}
                        ],
                        "preTokenBalances": [
                          {"accountIndex": 1, "mint": "%s", "owner": "CAROL",
                           "uiTokenAmount": {"amount": "5000000", "decimals": 6}}
                        ],
                        "postTokenBalances": [
                          {"accountIndex": 1, "mint": "%s", "owner": "CAROL",
                           "uiTokenAmount": {"amount": "3000000", "decimals": 6}},
                          {"accountIndex": 2, "mint": "%s", "owner": "DAVE",
                           "uiTokenAmount": {"amount": "2000000", "decimals": 6}}
                        ]
                      }
                    }
                  ]
                }
                """.formatted(SYSTEM, TOKEN, MINT, MINT, MINT, MINT);
    }

    /** 把「消息体 + meta 片段」包装成 getBlock 返回结构 */
    private static String transaction(String messageJson, String metaJson) {
        return """
                {
                  "blockhash": "block-1",
                  "transactions": [
                    {
                      "transaction": {
                        "signatures": ["sig-1"],
                        "message": %s
                      },
                      "meta": {
                        "err": null,
                        %s
                      }
                    }
                  ]
                }
                """.formatted(messageJson, metaJson);
    }
}