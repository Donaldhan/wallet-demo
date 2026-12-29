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
    void scanBlockSplitsEveryOutputIntoOneEvent() {
        transport.on("getblockhash", "\"bh-2\"");
        transport.on("getblock", """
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
                               "prevout": {"scriptPubKey": {"type": "pubkeyhash",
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
                """);

        List<ChainScanner.RawChainEvent> events = node.scanBlock(799999);

        assertEquals(3, events.size(), "coinbase + 两个有地址的输出 = 3 条事件");

        ChainScanner.RawChainEvent coinbase = events.get(0);
        assertEquals("cb", coinbase.txHash());
        assertNull(coinbase.fromAddress(), "coinbase 没有来源地址");
        assertEquals("bc1qminer", coinbase.toAddress());
        assertEquals(new BigInteger("625000000"), coinbase.amount());

        ChainScanner.RawChainEvent transfer = events.get(1);
        assertEquals("aa", transfer.txHash());
        assertEquals(0, transfer.eventIndex());
        assertEquals("bc1qsender", transfer.fromAddress());
        assertEquals("bc1qdeposit", transfer.toAddress());
        assertEquals(new BigInteger("50000000"), transfer.amount());
        assertEquals(799999L, transfer.blockHeight());
        assertEquals("bh-2", transfer.blockHash());
        assertEquals("BTC", transfer.assetCode());
        assertNull(transfer.contractAddress());
        assertTrue(transfer.rawPayload().contains("pubkeyhash"));

        ChainScanner.RawChainEvent dust = events.get(2);
        assertEquals("bc1qdust", dust.toAddress());
        assertEquals(new BigInteger("1"), dust.amount());
        assertEquals(2, dust.eventIndex());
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
}