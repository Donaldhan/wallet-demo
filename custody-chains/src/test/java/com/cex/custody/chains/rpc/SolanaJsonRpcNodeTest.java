package com.cex.custody.chains.rpc;

import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.core.chain.ChainScanner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Solana 节点实现用例：验证 slot 口径、finalized 确认数归一化、
 * 原生 transfer 指令解析，以及 SPL Token 用余额增量还原 owner 维度。
 */
class SolanaJsonRpcNodeTest {

    private static final String MINT = "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB";

    private FakeTransport transport;
    private SolanaJsonRpcNode node;

    @BeforeEach
    void setUp() {
        transport = new FakeTransport();
        node = new SolanaJsonRpcNode(transport, new TokenAssets(Map.of(MINT, "USDT")));
    }

    @Test
    void broadcastSendsBase64Payload() {
        transport.on("sendTransaction", "\"5sig\"");

        String signature = node.broadcast(new byte[]{0x01, 0x02, 0x03});

        assertEquals("5sig", signature);
        assertEquals("AQID", transport.paramsOf("sendTransaction").get(0));
        assertTrue(String.valueOf(transport.paramsOf("sendTransaction").get(1)).contains("base64"));
    }

    @Test
    void finalizedStatusNormalizesConfirmationsFromSlot() {
        transport.on("getSignatureStatuses", """
                {"context":{"slot":250000000},
                 "value":[{"slot":249999990,"confirmations":null,"err":null,
                           "confirmationStatus":"finalized"}]}
                """);
        transport.on("getSlot", "250000000");

        ChainRpc.TxStatus status = node.status("5sig");

        assertTrue(status.found());
        assertFalse(status.reverted());
        assertEquals(11, status.confirmations());
        assertEquals(249999990L, status.blockHeight());
    }

    @Test
    void onChainErrorIsMarkedAsReverted() {
        transport.on("getSignatureStatuses", """
                {"value":[{"slot":100,"confirmations":2,
                           "err":{"InstructionError":[0,{"Custom":1}]},
                           "confirmationStatus":"confirmed"}]}
                """);

        ChainRpc.TxStatus status = node.status("5sig");

        assertTrue(status.found());
        assertTrue(status.reverted());
        assertEquals(2, status.confirmations());
    }

    @Test
    void unknownSignatureReturnsMinusOne() {
        transport.on("getSignatureStatuses", "{\"value\":[null]}");
        transport.on("getSignatureStatuses", "{\"value\":[null]}");

        assertEquals(-1, node.confirmations("5sig"));
        assertFalse(node.status("5sig").found());
    }

    @Test
    void nativeBalanceReadsLamports() {
        transport.on("getBalance", "{\"context\":{\"slot\":1},\"value\":5000}");

        assertEquals(BigInteger.valueOf(5_000), node.balance("owner", null));
    }

    @Test
    void tokenBalanceSumsAllOwnerTokenAccounts() {
        transport.on("getTokenAccountsByOwner", """
                {"value":[
                  {"account":{"data":{"parsed":{"info":{"tokenAmount":{"amount":"1000"}}}}}},
                  {"account":{"data":{"parsed":{"info":{"tokenAmount":{"amount":"2500"}}}}}}
                ]}
                """);

        assertEquals(BigInteger.valueOf(3_500), node.balance("owner", MINT));
        assertTrue(String.valueOf(transport.paramsOf("getTokenAccountsByOwner").get(1))
                .contains(MINT));
    }

    @Test
    void scanBlockRestoresNativeAndSplTransfers() {
        transport.on("getBlock", """
                {
                  "blockhash": "block-1",
                  "blockHeight": 250000000,
                  "transactions": [
                    {
                      "transaction": {
                        "signatures": ["sig-native"],
                        "message": {"instructions": [
                          {"program": "system",
                           "parsed": {"type": "transfer",
                                      "info": {"source": "ALICE", "destination": "BOB",
                                               "lamports": 1500000}}}
                        ]}
                      },
                      "meta": {"err": null}
                    },
                    {
                      "transaction": {
                        "signatures": ["sig-token"],
                        "message": {"instructions": []}
                      },
                      "meta": {
                        "err": null,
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
                """.formatted(MINT, MINT, MINT));

        List<ChainScanner.RawChainEvent> events = node.scanBlock(250000000);

        assertEquals(2, events.size());
        ChainScanner.RawChainEvent nativeTransfer = events.get(0);
        assertEquals("sig-native", nativeTransfer.txHash());
        assertEquals("ALICE", nativeTransfer.fromAddress());
        assertEquals("BOB", nativeTransfer.toAddress());
        assertEquals(BigInteger.valueOf(1_500_000), nativeTransfer.amount());
        assertEquals("SOL", nativeTransfer.assetCode());
        assertEquals(250000000L, nativeTransfer.blockHeight());
        assertEquals("block-1", nativeTransfer.blockHash());

        ChainScanner.RawChainEvent tokenTransfer = events.get(1);
        assertEquals("sig-token", tokenTransfer.txHash());
        assertEquals("CAROL", tokenTransfer.fromAddress(), "付款方由同 mint 的负增量还原");
        assertEquals("DAVE", tokenTransfer.toAddress(), "收款方是 owner，不是 token account");
        assertEquals(BigInteger.valueOf(2_000_000), tokenTransfer.amount());
        assertEquals("USDT", tokenTransfer.assetCode());
        assertEquals(MINT, tokenTransfer.contractAddress());
    }

    @Test
    void skippedSlotIsRepresentedWithoutBreakingCursor() {
        transport.failNext("getBlock", -32007, "Slot 100 was skipped, or missing due to ledger jump to recent snapshot");
        transport.failNext("getBlock", -32007, "Slot 100 was skipped, or missing due to ledger jump to recent snapshot");

        assertEquals("skipped:100", node.blockHash(100));
        assertTrue(node.scanBlock(100).isEmpty());
        assertEquals(2, transport.count("getBlock"));
    }

    @Test
    void latestHeightUsesFinalizedSlot() {
        transport.on("getSlot", "250000123");

        assertEquals(250000123L, node.latestHeight());
        assertTrue(String.valueOf(transport.paramsOf("getSlot").get(0)).contains("finalized"));
    }
}