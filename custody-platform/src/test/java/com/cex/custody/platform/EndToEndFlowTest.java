package com.cex.custody.platform;

import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.StateMachines;
import com.cex.custody.platform.domain.Deposit;
import com.cex.custody.platform.domain.Ledger;
import com.cex.custody.platform.domain.Wallet;
import com.cex.custody.platform.domain.Withdrawal;
import com.cex.custody.platform.service.LedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 全链路集成测试：充值扫描 -> 确认入账 -> 提币冻结结算 -> 阈值签名 -> 广播 -> 确认完成。
 * 不使用任何外部依赖（内存仓储 + 模拟节点），可在 CI 中稳定重复执行。
 */
class EndToEndFlowTest {

    private static final String USER = "U1001";
    private static final BigInteger FIVE_ETH = new BigInteger("5000000000000000000");
    private static final BigInteger ONE_ETH = new BigInteger("1000000000000000000");
    private static final BigInteger FEE = new BigInteger("10000000000000000");

    private CustodyEngine engine;
    private Wallet hot;
    private Wallet deposit;

    @BeforeEach
    void setUp() {
        engine = new CustodyEngine(PlatformConfig.standalone(), message -> { });
        hot = engine.createPlatformWallet(Chain.ETH, "DOM-HOT", "W-HOT-ETH");
        deposit = engine.createDepositAddress(Chain.ETH, USER);
    }

    @Test
    void depositIsScannedConfirmedAndCreditedExactlyOnce() {
        String txHash = engine.submitDeposit(Chain.ETH, "0x" + "aa".repeat(20), deposit.address(),
                "ETH", null, FIVE_ETH);

        engine.mine(Chain.ETH);
        engine.scanOnce();
        assertEquals(1, engine.depositRepository().allOrders().size());
        Deposit.Order order = engine.depositRepository().allOrders().get(0);
        assertEquals(StateMachines.CONFIRMING, order.status());
        assertEquals(txHash, order.txHash());

        // 重复扫描不产生第二条事件（幂等）
        engine.scanOnce();
        engine.scanOnce();
        assertEquals(1, engine.depositRepository().allOrders().size());

        for (int i = 0; i < 3; i++) {
            engine.mine(Chain.ETH);
            engine.scanOnce();
        }
        Deposit.Order credited = engine.depositRepository().allOrders().get(0);
        assertEquals(StateMachines.CREDITED, credited.status());
        assertEquals(FIVE_ETH, engine.ledger().balance(LedgerService.userAvailable(USER, "ETH")));
        assertEquals(FIVE_ETH, engine.ledger().balance(
                LedgerService.platformWallet(deposit.walletId(), "ETH")));

        // 已入账订单不会被再次入账
        engine.mine(Chain.ETH);
        engine.scanOnce();
        assertEquals(FIVE_ETH, engine.ledger().balance(LedgerService.userAvailable(USER, "ETH")));
        assertEquals(1, reconcileDebitCredit());
    }

    @Test
    void withdrawalFlowsFromFreezeToCompletedOnChainConfirmation() {
        fundUser(ONE_ETH.multiply(BigInteger.valueOf(3)));
        // 先把资产从充值地址归集到热钱包，否则热钱包没有链上资产可支付
        consolidateToHot(ONE_ETH);
        String to = "0x" + "bb".repeat(20);
        engine.policy().allowAddress(to);

        Withdrawal withdrawal = engine.withdraw("CR-1", USER, Chain.ETH, "ETH", hot.walletId(),
                to, ONE_ETH, FEE);

        assertEquals(StateMachines.PROCESSING, withdrawal.status());
        // 结算后冻结已释放，资金停在提币清算科目等待链上支付
        assertEquals(BigInteger.ZERO, engine.ledger().balance(LedgerService.userFrozen(USER, "ETH")));
        assertEquals(ONE_ETH, engine.ledger().balance(LedgerService.withdrawClearing("ETH")));

        engine.broadcastOnce();
        assertEquals(StateMachines.PROCESSING, withdrawal.status());

        for (int i = 0; i < 3; i++) {
            engine.mine(Chain.ETH);
            engine.broadcastOnce();
        }

        Withdrawal completed = engine.withdrawals().require(withdrawal.withdrawalNo());
        assertEquals(StateMachines.COMPLETED, completed.status());
        assertEquals(BigInteger.ZERO, engine.ledger().balance(LedgerService.userFrozen(USER, "ETH")));
        assertEquals(BigInteger.ZERO, engine.ledger().balance(LedgerService.withdrawClearing("ETH")));
        // 归集进来 1-0.01，提币付出 1-0.01，热钱包归零
        assertEquals(BigInteger.ZERO, engine.ledger().balance(
                LedgerService.platformWallet(hot.walletId(), "ETH")));
        assertEquals(FEE, engine.ledger().balance(LedgerService.feeIncome("ETH")));
        // 3 ETH 充值 - 1 ETH 提币
        assertEquals(new BigInteger("2000000000000000000"),
                engine.ledger().balance(LedgerService.userAvailable(USER, "ETH")));
        assertEquals(1, reconcileDebitCredit());
    }

    @Test
    void withdrawalIsIdempotentByClientRequestId() {
        fundUser(ONE_ETH.multiply(BigInteger.valueOf(2)));
        consolidateToHot(ONE_ETH);
        String to = "0x" + "cc".repeat(20);
        engine.policy().allowAddress(to);

        Withdrawal first = engine.withdraw("CR-2", USER, Chain.ETH, "ETH", hot.walletId(), to, ONE_ETH, FEE);
        Withdrawal second = engine.withdraw("CR-2", USER, Chain.ETH, "ETH", hot.walletId(), to, ONE_ETH, FEE);
        assertEquals(first.withdrawalNo(), second.withdrawalNo());
        assertEquals(1, engine.withdrawalRepository().all().size());
    }

    @Test
    void withdrawalRejectsAddressOutsideWhitelist() {
        fundUser(ONE_ETH.multiply(BigInteger.valueOf(2)));
        CustodyException error = assertThrows(CustodyException.class, () -> engine.withdraw(
                "CR-3", USER, Chain.ETH, "ETH", hot.walletId(), "0x" + "dd".repeat(20), ONE_ETH, FEE));
        assertEquals("POLICY_ADDRESS_NOT_ALLOWED", error.code());
        assertEquals(0, engine.withdrawalRepository().all().size());
    }

    @Test
    void withdrawalBeyondBalanceIsRejectedByLedger() {
        fundUser(ONE_ETH);
        String to = "0x" + "ee".repeat(20);
        engine.policy().allowAddress(to);
        CustodyException error = assertThrows(CustodyException.class, () -> engine.withdraw(
                "CR-4", USER, Chain.ETH, "ETH", hot.walletId(), to,
                ONE_ETH.multiply(BigInteger.valueOf(2)), FEE));
        assertEquals("LEDGER_INSUFFICIENT_BALANCE", error.code());
    }

    @Test
    void consolidationMovesPlatformAssetWithoutTouchingUserEquity() {
        fundUser(FIVE_ETH);
        BigInteger userBefore = engine.ledger().balance(LedgerService.userAvailable(USER, "ETH"));

        var order = engine.consolidate(Chain.ETH, "ETH", deposit.walletId(), hot.walletId(),
                FIVE_ETH, FEE);
        assertTrue(order.status().equals(StateMachines.PENDING_CONFIRMATION)
                || order.status().equals(StateMachines.READY_TO_SIGN));

        engine.broadcastOnce();
        for (int i = 0; i < 3; i++) {
            engine.mine(Chain.ETH);
            engine.broadcastOnce();
        }
        assertEquals(StateMachines.SUCCESS, engine.consolidations().require(order.consolidationNo()).status());
        assertEquals(userBefore,
                engine.ledger().balance(LedgerService.userAvailable(USER, "ETH")),
                "归集不得改变用户权益");
        assertEquals(FIVE_ETH.subtract(FEE),
                engine.ledger().balance(LedgerService.platformWallet(hot.walletId(), "ETH")));
        assertEquals(BigInteger.ZERO,
                engine.ledger().balance(LedgerService.consolidationInFlight("ETH")));
        assertEquals(1, reconcileDebitCredit());
    }

    @Test
    void outboxPublishesDepositEventAfterCredit() {
        fundUser(FIVE_ETH);
        assertEquals(1, engine.outboxRepository().all().size());
        assertTrue(!engine.outboxRepository().all().get(0).published());
        assertEquals(1, engine.publishOutboxOnce());
        assertTrue(engine.outboxRepository().all().get(0).published());
        // 已投递事件不会被重复取走
        assertEquals(0, engine.publishOutboxOnce());
    }

    private void consolidateToHot(BigInteger amount) {
        var order = engine.consolidate(Chain.ETH, "ETH", deposit.walletId(), hot.walletId(), amount, FEE);
        assertTrue(order.status().equals(StateMachines.PENDING_CONFIRMATION),
                "归集应进入待确认，实际 " + order.status());
        engine.broadcastOnce();
        for (int i = 0; i < 3; i++) {
            engine.mine(Chain.ETH);
            engine.broadcastOnce();
        }
        assertEquals(StateMachines.SUCCESS,
                engine.consolidations().require(order.consolidationNo()).status());
    }

    private void fundUser(BigInteger amount) {
        engine.submitDeposit(Chain.ETH, "0x" + "aa".repeat(20), deposit.address(), "ETH", null, amount);
        engine.mine(Chain.ETH);
        engine.scanOnce();
        for (int i = 0; i < 3; i++) {
            engine.mine(Chain.ETH);
            engine.scanOnce();
        }
    }

    /** 校验整本账借贷平衡：所有事务借方合计 == 贷方合计 */
    private int reconcileDebitCredit() {
        BigInteger debit = BigInteger.ZERO;
        BigInteger credit = BigInteger.ZERO;
        for (Ledger.Transaction transaction : engine.ledgerTransactions()) {
            assertEquals(transaction.debitTotal(), transaction.creditTotal(),
                    "事务借贷不平: " + transaction.ledgerTxNo());
            debit = debit.add(transaction.debitTotal());
            credit = credit.add(transaction.creditTotal());
        }
        assertEquals(debit, credit);
        return 1;
    }
}