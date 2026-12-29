package com.cex.custody.chains.rpc;

import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.core.chain.ChainScanner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bitcoin Core 节点实现用例：全部走离线 JSON 夹具，不依赖真实节点。
 * 重点验证金额精度、未确认/不存在两种语义、区块内多输出的事件切分。
 */
class BitcoinCoreNodeTest {

    private static final String DEPOSIT_ADDRESS = "bc1qdepositaddress";

    private FakeTransport transport;
    private BitcoinCoreNode node;

    @BeforeEach
    void setUp() {
        transport = new FakeTransport();
        node = new BitcoinCoreNode(transport);
    }

    @Test
    void broadcastSendsHexAndReturnsNodeTxid() {
        transport.on("sendrawtransaction", "\"5f2a11\"");

        String txHash = node.broadcast(new byte[]{0x01, 0x02, 0x03});

        assertEquals("5f2a11", txHash);
        assertEquals("010203", transport.paramsOf("sendrawtransaction").get(0));
    }

    @Test
    void statusReadsConfirmationsBlockHashAndHeight() {
        transport.on("getrawtransaction",
                "{\"txid\":\"aa\",\"confirmations\":3,\"blockhash\":\"bh-1\"}");
        transport.on("getblockheader", "{\"height\":799998}");

        ChainRpc.TxStatus status = node.status("aa");

        assertTrue(status.found());
        assertEquals(3, status.confirmations());
        assertEquals("bh-1", status.blockHash());
        assertEquals(799998L, status.blockHeight());
        assertFalse(status.reverted());
    }

    @Test
    void mempoolTransactionIsFoundWithZeroConfirmations() {
        transport.on("getrawtransaction", "{\"txid\":\"bb\",\"confirmations\":0}");

        ChainRpc.TxStatus status = node.status("bb");

        assertTrue(status.found(), "未确认交易不能被判定为节点不认识");
        assertEquals(0, status.confirmations());
        assertNull(status.blockHash());
    }

    @Test
    void unknownTransactionReturnsMinusOne() {
        transport.failNext("getrawtransaction", -5, "No such mempool or blockchain transaction");
        assertEquals(ChainRpc.TxStatus.notFound("cc").found(), node.status("cc").found());

        transport.failNext("getrawtransaction", -5, "No such mempool or blockchain transaction");
        assertEquals(-1, node.confirmations("cc"));
    }

    @Test
    void missingTxindexIsNotTreatedAsTransactionMissing() {
        transport.failNext("getrawtransaction", -5,
                "No such mempool transaction. Use -txindex or provide a block hash for transaction");

        CustodyException error = assertThrows(CustodyException.class, () -> node.status("dd"));
        assertEquals("NODE_NOT_INDEXED", error.code());
    }

    @Test
    void balanceUsesScantxoutsetByDefault() {
        transport.on("scantxoutset",
                "{\"success\":true,\"total_amount\":0.00123456,\"unspents\":[]}");

        BigInteger balance = node.balance(DEPOSIT_ADDRESS, null);

        assertEquals(new BigInteger("123456"), balance);
        assertEquals("start", transport.paramsOf("scantxoutset").get(0));
        assertEquals(List.of("addr(" + DEPOSIT_ADDRESS + ")"),
                transport.paramsOf("scantxoutset").get(1));
    }

    @Test
    void balanceCanSwitchToListunspent() {
        BitcoinCoreNode listunspent = new BitcoinCoreNode(transport, BitcoinCoreNode.BALANCE_LISTUNSPENT);
        transport.on("listunspent", "[{\"amount\":0.001},{\"amount\":0.0002}]");

        assertEquals(new BigInteger("120000"), listunspent.balance(DEPOSIT_ADDRESS, null));
        assertEquals(1, transport.count("listunspent"));
    }

    @Test
    void amountWithMoreThanEightDecimalsIsRejected() {
        transport.on("scantxoutset", "{\"success\":true,\"total_amount\":0.000000001}");

        CustodyException error = assertThrows(CustodyException.class,
                () -> node.balance(DEPOSIT_ADDRESS, null));
        assertEquals("AMOUNT_PRECISION", error.code());
    }

    @Test
    void scanBlockProducesUtxoCreateAndSpendFacts() {
        transport.on("getblockhash", "\"bh-2\"");
        transport.on("getblock", blockWithPrevout());

        List<ChainScanner.RawChainEvent> events = node.scanBlock(799999);

        // coinbase 被跳过；tx aa 产生 3 个 CREATE（含无地址的 nulldata 输出）+ 1 个 SPEND
        assertEquals(4, events.size());
        assertEquals(3, transport.paramsOf("getblock").get(1), "默认请求 verbosity=3");

        ChainScanner.RawChainEvent deposit = events.get(0);
        assertEquals(ChainScanner.EventType.UTXO_CREATE, deposit.eventType());
        assertEquals("aa", deposit.txHash());
        assertEquals(0, deposit.eventIndex());
        assertNull(deposit.fromAddress(), "UTXO 模型下输出没有来源地址");
        assertEquals("bc1qdeposit", deposit.toAddress());
        assertEquals(new BigInteger("50000000"), deposit.amount());
        assertEquals("aa:0", deposit.outpoint());
        assertEquals(799999L, deposit.blockHeight());
        assertEquals("bh-2", deposit.blockHash());
        assertEquals("BTC", deposit.assetCode());
        assertTrue(deposit.rawPayload().contains("pubkeyhash"));

        ChainScanner.RawChainEvent opReturn = events.get(1);
        assertEquals(1, opReturn.eventIndex());
        assertNull(opReturn.toAddress(), "无地址输出仍保留为 UTXO 事实");
        assertEquals("aa:1", opReturn.outpoint());
        assertTrue(opReturn.rawPayload().contains("nulldata"));

        ChainScanner.RawChainEvent dust = events.get(2);
        assertEquals(2, dust.eventIndex());
        assertEquals("bc1qdust", dust.toAddress());
        assertEquals(new BigInteger("1"), dust.amount());

        ChainScanner.RawChainEvent spend = events.get(3);
        assertEquals(ChainScanner.EventType.UTXO_SPEND, spend.eventType());
        assertEquals(ChainScanner.SPEND_EVENT_INDEX_OFFSET, spend.eventIndex());
        assertEquals("bc1qsender", spend.fromAddress(), "消费方来自 prevout 的 scriptPubKey");
        assertNull(spend.toAddress());
        assertEquals(new BigInteger("50010000"), spend.amount(), "SPEND 金额取自 prevout");
        assertEquals("ff:0", spend.outpoint());
    }

    @Test
    void fallsBackToVerbosityTwoWhenNodeRejectsPrevout() {
        transport.failNext("getblock", -8, "Unknown verbosity");
        transport.on("getblock", blockWithoutPrevout());
        transport.on("getblockhash", "\"bh-2\"");
        transport.on("getblockhash", "\"bh-2\"");
        transport.on("getblock", blockWithoutPrevout());

        List<ChainScanner.RawChainEvent> first = node.scanBlock(799999);
        assertEquals(2, transport.count("getblock"), "先尝试 3 失败，再以 2 重试");
        assertEquals(4, first.size());

        ChainScanner.RawChainEvent spend = first.get(3);
        assertEquals("ff:0", spend.outpoint(), "prevout 缺失时仍保留 outpoint");
        assertNull(spend.fromAddress());
        assertEquals(BigInteger.ZERO, spend.amount());

        // 回退标记已缓存：后续扫描直接使用 verbosity=2
        List<ChainScanner.RawChainEvent> second = node.scanBlock(799999);
        assertEquals(3, transport.count("getblock"));
        assertEquals(4, second.size());
        assertEquals(2, transport.lastParamsOf("getblock").get(1), "回退后固定使用 verbosity=2");
    }

    @Test
    void blockHashForwardsHeightToNode() {
        transport.on("getblockhash", "\"bh-3\"");

        assertEquals("bh-3", node.blockHash(800000));
        assertEquals(800000L, transport.paramsOf("getblockhash").get(0));
    }

    @Test
    void tokenBalanceIsUnsupportedOnBitcoin() {
        CustodyException error = assertThrows(CustodyException.class,
                () -> node.balance(DEPOSIT_ADDRESS, "0xdead"));
        assertEquals("ASSET_UNSUPPORTED", error.code());
    }

    // ------------------------------------------------------------ fixtures

    /** verbosity=3：vin 带 prevout（金额 + 脚本），可以还原消费方 */
    private static String blockWithPrevout() {
        return """
                {
                  "hash": "bh-2",
                  "height": 799999,
                  "tx": [
                    {
                      "txid": "cb",
                      "vin": [{"coinbase": "03"}],
                      "vout": [{"n": 0, "value": 6.25,
                                "scriptPubKey": {"type": "pubkeyhash", "address": "bc1qminer"}}]
                    },
                    {
                      "txid": "aa",
                      "vin": [{"txid": "ff", "vout": 0,
                               "prevout": {"value": 0.5001,
                                           "scriptPubKey": {"type": "pubkeyhash",
                                                            "address": "bc1qsender"}}}],
                      "vout": [
                        {"n": 0, "value": 0.5,
                         "scriptPubKey": {"type": "pubkeyhash", "address": "bc1qdeposit"}},
                        {"n": 1, "value": 0.4999,
                         "scriptPubKey": {"type": "nulldata"}},
                        {"n": 2, "value": 0.00000001,
                         "scriptPubKey": {"type": "pubkeyhash", "address": "bc1qdust"}}
                      ]
                    }
                  ]
                }
                """;
    }

    /** verbosity=2：vin 只有 txid/vout，没有 prevout */
    private static String blockWithoutPrevout() {
        return """
                {
                  "hash": "bh-2",
                  "height": 799999,
                  "tx": [
                    {
                      "txid": "cb",
                      "vin": [{"coinbase": "03"}],
                      "vout": [{"n": 0, "value": 6.25,
                                "scriptPubKey": {"type": "pubkeyhash", "address": "bc1qminer"}}]
                    },
                    {
                      "txid": "aa",
                      "vin": [{"txid": "ff", "vout": 0}],
                      "vout": [
                        {"n": 0, "value": 0.5,
                         "scriptPubKey": {"type": "pubkeyhash", "address": "bc1qdeposit"}},
                        {"n": 1, "value": 0.4999,
                         "scriptPubKey": {"type": "nulldata"}},
                        {"n": 2, "value": 0.00000001,
                         "scriptPubKey": {"type": "pubkeyhash", "address": "bc1qdust"}}
                      ]
                    }
                  ]
                }
                """;
    }
}