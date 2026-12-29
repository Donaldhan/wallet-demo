package com.cex.custody.platform;

import com.cex.custody.core.Chain;
import com.cex.custody.platform.domain.ChainResource;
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
 * UTXO 台账写穿用例：扫描 CREATE 入库、SPEND 标记已花费、LOCKED 不被覆盖。
 */
class UtxoLedgerTest {

    private static final String DEPOSIT = "bc1qdeposit";

    private WalletRepository wallets;
    private TestBtcNode node;
    private ScannerWorker worker;

    @BeforeEach
    void setUp() {
        wallets = new WalletRepository.InMemory();
        DepositRepository deposits = new DepositRepository.InMemory();
        DepositService depositService = new DepositService(deposits,
                new LedgerService(new LedgerRepository.InMemory()), new OutboxRepository.InMemory(),
                wallets, PlatformConfig.standalone());
        node = new TestBtcNode();
        worker = new ScannerWorker(Map.of(Chain.BTC, node), depositService, wallets,
                PlatformConfig.standalone(), message -> { });
        wallets.save(new Wallet("W-DEP", Chain.BTC, "DOM-DEPOSIT", DEPOSIT, new byte[]{1},
                "KS-DEP", "U4001", true));
    }

    @Test
    void scanWritesThroughUtxoAndMarksSpend() {
        node.block(1, "h1", TestBtcNode.events(
                TestBtcNode.create("tx1", 0, DEPOSIT, BigInteger.valueOf(50_000), 1, "h1"),
                TestBtcNode.create("tx2", 0, DEPOSIT, BigInteger.valueOf(70_000), 1, "h1"),
                TestBtcNode.create("tx3", 0, "bc1qother", BigInteger.valueOf(90_000), 1, "h1")));

        worker.runOnce();

        ChainResource.Utxo utxo = wallets.utxo("tx1", 0).orElseThrow();
        assertEquals("AVAILABLE", utxo.status());
        assertEquals(1L, utxo.blockHeight());
        assertEquals(3, utxo.confirmationsAt(3), "确认数按当前高度实时计算");
        assertTrue(wallets.utxo("tx3", 0).isEmpty(), "非平台地址的 UTXO 不入台账");

        // 一笔已被业务锁定，另一笔可直接花费
        assertTrue(wallets.tryLockUtxo("tx2", 0, "CONSOLIDATION-1"));

        node.block(2, "h2", TestBtcNode.events(
                TestBtcNode.spend("spend1", 0, "tx1", 0, 2, "h2"),
                TestBtcNode.spend("spend2", 0, "tx2", 0, 2, "h2")));

        worker.runOnce();

        assertEquals("SPENT", wallets.utxo("tx1", 0).orElseThrow().status());
        assertEquals("LOCKED", wallets.utxo("tx2", 0).orElseThrow().status(),
                "正在签名的 UTXO 被链上花费时不得直接改成 SPENT");
    }

    @Test
    void confirmationsGateUsesCurrentHeight() {
        node.block(1, "h1", List.of(TestBtcNode.create("tx4", 0, DEPOSIT,
                BigInteger.valueOf(10_000), 1, "h1")));
        worker.runOnce();

        assertEquals(1, wallets.utxos(DEPOSIT, "AVAILABLE", 1, 1).size());
        assertTrue(wallets.utxos(DEPOSIT, "AVAILABLE", 3, 1).isEmpty());
        assertEquals(1, wallets.utxos(DEPOSIT, "AVAILABLE", 3, 3).size(), "高度增长后确认数随之增加");
    }
}