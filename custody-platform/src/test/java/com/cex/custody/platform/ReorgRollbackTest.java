package com.cex.custody.platform;

import com.cex.custody.core.Chain;
import com.cex.custody.core.StateMachines;
import com.cex.custody.platform.domain.Wallet;
import com.cex.custody.platform.repository.DepositRepository;
import com.cex.custody.platform.repository.LedgerRepository;
import com.cex.custody.platform.repository.OutboxRepository;
import com.cex.custody.platform.repository.WalletRepository;
import com.cex.custody.platform.service.DepositService;
import com.cex.custody.platform.service.LedgerService;
import com.cex.custody.platform.worker.ScannerWorker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 重组回滚用例：区块哈希变化后，游标回退重扫，订单按是否已入账分别处置。
 */
class ReorgRollbackTest {

    private static final String DEPOSIT = "bc1qdeposit";
    private static final String USER = "U3001";

    private WalletRepository wallets;
    private DepositRepository deposits;
    private LedgerService ledger;
    private TestBtcNode node;
    private ScannerWorker worker;

    @BeforeEach
    void setUp() {
        wallets = new WalletRepository.InMemory();
        deposits = new DepositRepository.InMemory();
        ledger = new LedgerService(new LedgerRepository.InMemory());
        DepositService depositService = new DepositService(deposits, ledger,
                new OutboxRepository.InMemory(), wallets, PlatformConfig.standalone());
        node = new TestBtcNode();
        worker = new ScannerWorker(Map.of(Chain.BTC, node), depositService, wallets,
                PlatformConfig.standalone(), message -> { });
        wallets.save(new Wallet("W-DEP", Chain.BTC, "DOM-DEPOSIT", DEPOSIT, new byte[]{1},
                "KS-DEP", USER, true));
    }

    @Test
    void reorgOrphansUncreditedDepositAndRewindsCursor() {
        node.block(1, "h1", List.of())
                .block(2, "h2", List.of())
                .block(3, "h3", List.of())
                .block(4, "h4", List.of())
                .block(5, "h5", List.of(TestBtcNode.create("tx1", 0, DEPOSIT,
                        BigInteger.valueOf(100_000), 5, "h5")));

        worker.runOnce();

        assertEquals(StateMachines.CONFIRMING, deposits.allOrders().get(0).status());
        assertEquals("h5", wallets.checkpoint("BTC").orElseThrow().lastBlockHash());
        assertTrue(wallets.utxo("tx1", 0).isPresent(), "扫描应写穿 UTXO 台账");

        // 重组：高度 5 换成另一条链，原交易消失
        node.reorg(5, "h5b", List.of());
        worker.runOnce();

        assertEquals(StateMachines.ORPHANED, deposits.allOrders().get(0).status());
        assertEquals("h5b", wallets.checkpoint("BTC").orElseThrow().lastBlockHash());
        assertTrue(wallets.utxo("tx1", 0).isEmpty(), "分叉高度之后的 UTXO 必须被作废");
    }

    @Test
    void creditedDepositMovesToReconciliationWithoutTouchingLedger() {
        node.block(1, "h1", List.of())
                .block(2, "h2", List.of(TestBtcNode.create("tx2", 0, DEPOSIT,
                        BigInteger.valueOf(600_000), 2, "h2")))
                .block(3, "h3", List.of())
                .block(4, "h4", List.of())
                .block(5, "h5", List.of())
                .block(6, "h6", List.of())
                .block(7, "h7", List.of());

        worker.runOnce();

        assertEquals(StateMachines.CREDITED, deposits.allOrders().get(0).status());
        BigInteger credited = ledger.balance(LedgerService.userAvailable(USER, "BTC"));
        assertEquals(BigInteger.valueOf(600_000), credited);

        node.reorg(7, "h7b", List.of());
        worker.runOnce();

        assertEquals(StateMachines.NEEDS_RECONCILIATION, deposits.allOrders().get(0).status(),
                "已入账充值遇到重组只转人工对账，不自动冲正");
        assertEquals(credited, ledger.balance(LedgerService.userAvailable(USER, "BTC")),
                "账本余额不得被重组自动改写");
    }
}