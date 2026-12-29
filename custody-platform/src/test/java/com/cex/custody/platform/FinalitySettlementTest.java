package com.cex.custody.platform;

import com.cex.custody.core.Chain;
import com.cex.custody.core.chain.ChainNode;
import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.core.chain.ChainScanner;
import com.cex.custody.platform.domain.ChainTx;
import com.cex.custody.platform.repository.ChainTxRepository;
import com.cex.custody.platform.worker.BroadcasterWorker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 广播器最终性用例：Solana 用 finalized 判定完成，不再依赖确认数；
 * 链上失败（Finality=FAILED）直接置 FAILED 且不回调业务完成。
 */
class FinalitySettlementTest {

    private ChainTxRepository.InMemory chainTransactions;
    private List<String> settled;
    private TestSolNode node;
    private BroadcasterWorker worker;

    @BeforeEach
    void setUp() {
        chainTransactions = new ChainTxRepository.InMemory();
        settled = new ArrayList<>();
        node = new TestSolNode();
        worker = new BroadcasterWorker(Map.of(Chain.SOL, node), chainTransactions,
                PlatformConfig.standalone(),
                Map.of("WITHDRAWAL", (bizId, txHash) -> settled.add(bizId)), message -> { });
        chainTransactions.save(new ChainTx.Transaction("sig-1", "SOL", "WITHDRAWAL", "WD-1",
                new byte[]{1}, ChainTx.BROADCAST, 0, null, 0));
    }

    @Test
    void finalizedSettlesEvenWhenConfirmationsAreZero() {
        node.status = new ChainRpc.TxStatus("sig-1", true, 0, null, 100, false,
                ChainRpc.Finality.FINALIZED);

        worker.runOnce();

        assertEquals(List.of("WD-1"), settled);
        assertEquals(1, chainTransactions.byStatus(ChainTx.CONFIRMED).size());
    }

    @Test
    void confirmedButNotFinalizedKeepsWaiting() {
        node.status = new ChainRpc.TxStatus("sig-1", true, 0, null, 100, false,
                ChainRpc.Finality.CONFIRMED);

        worker.runOnce();

        assertTrue(settled.isEmpty());
        assertEquals(1, chainTransactions.byStatus(ChainTx.BROADCAST).size());
    }

    @Test
    void failedFinalityMarksChainTxFailedWithoutSettling() {
        node.status = new ChainRpc.TxStatus("sig-1", true, 0, null, 100, true,
                ChainRpc.Finality.FAILED);

        worker.runOnce();

        assertTrue(settled.isEmpty(), "执行失败的交易不得回调业务完成");
        assertEquals(1, chainTransactions.byStatus(ChainTx.FAILED).size());
    }

    private static final class TestSolNode implements ChainNode {

        private ChainRpc.TxStatus status = ChainRpc.TxStatus.notFound("sig-1");

        @Override
        public ChainRpc.TxStatus status(String txHash) {
            return status;
        }

        @Override
        public int confirmations(String txHash) {
            return status.confirmations();
        }

        @Override
        public long latestHeight() {
            return 100;
        }

        @Override
        public String broadcast(byte[] rawTx) {
            return "sig-1";
        }

        @Override
        public BigInteger balance(String address, String contractAddress) {
            return BigInteger.ZERO;
        }

        @Override
        public List<ChainScanner.RawChainEvent> scanBlock(long height) {
            return List.of();
        }

        @Override
        public String blockHash(long height) {
            return "hash-" + height;
        }
    }
}