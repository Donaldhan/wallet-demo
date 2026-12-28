package com.cex.custody.platform.service;

import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.Ids;
import com.cex.custody.core.StateMachines;
import com.cex.custody.platform.domain.Ledger;
import com.cex.custody.platform.domain.Wallet;
import com.cex.custody.platform.domain.Withdrawal;
import com.cex.custody.platform.repository.OutboxRepository;
import com.cex.custody.platform.repository.WalletRepository;
import com.cex.custody.platform.repository.WithdrawalRepository;

import java.math.BigInteger;
import java.util.List;

/**
 * 提币服务。状态机与账务严格同步：
 *   FROZEN   -> 冻结分录（用户可用 -> 用户冻结）
 *   PROCESSING -> 结算分录（用户冻结 -> 提币清算）
 *   COMPLETED  -> 支付分录（提币清算 -> 平台钱包资产）+ 手续费收入
 *   REJECTED   -> 释放分录（用户冻结 -> 用户可用）
 */
public final class WithdrawalService {

    private final WithdrawalRepository withdrawals;
    private final LedgerService ledger;
    private final PolicyEngine policy;
    private final WalletRepository wallets;
    private final OutboxRepository outbox;

    public WithdrawalService(WithdrawalRepository withdrawals, LedgerService ledger, PolicyEngine policy,
                             WalletRepository wallets, OutboxRepository outbox) {
        this.withdrawals = withdrawals;
        this.ledger = ledger;
        this.policy = policy;
        this.wallets = wallets;
        this.outbox = outbox;
    }

    /** 创建提币单：风控 -> 冻结 -> 待审批 */
    public Withdrawal create(String clientRequestId, String userId, String fromWalletId, Chain chain,
                             String assetCode, String toAddress, BigInteger amount, BigInteger fee) {
        Withdrawal existing = withdrawals.findByClientRequestId(clientRequestId).orElse(null);
        if (existing != null) {
            return existing;
        }
        if (fee.signum() < 0 || fee.compareTo(amount) >= 0) {
            throw new CustodyException("WITHDRAWAL_FEE_INVALID", "手续费必须非负且小于提币金额");
        }
        policy.checkWithdrawal(chain, assetCode, toAddress, amount);

        Wallet wallet = wallets.byId(fromWalletId)
                .orElseThrow(() -> new CustodyException("WALLET_NOT_FOUND", "钱包不存在: " + fromWalletId));

        ledger.ensureUserAccounts(userId, assetCode);
        ledger.ensurePlatformAccounts(fromWalletId, assetCode);

        String withdrawalNo = Ids.next("WD");
        Withdrawal withdrawal = new Withdrawal(withdrawalNo, clientRequestId, userId, chain, assetCode,
                wallet.address(), toAddress, amount, fee, null, nativeDecimals(chain, assetCode),
                StateMachines.CREATED, null, null, null, null);

        withdrawal = withdrawal.transit(StateMachines.RISK_CHECKING);
        withdrawal = withdrawal.transit(StateMachines.FROZEN);

        ledger.post("WITHDRAWAL_FREEZE", withdrawalNo, List.of(
                new Ledger.Entry(LedgerService.userAvailable(userId, assetCode), "DEBIT", amount),
                new Ledger.Entry(LedgerService.userFrozen(userId, assetCode), "CREDIT", amount)));

        if (!withdrawals.insert(withdrawal)) {
            throw new CustodyException("WITHDRAWAL_DUPLICATE", "提币单号冲突: " + withdrawalNo);
        }
        return withdrawal;
    }

    public Withdrawal approve(String withdrawalNo) {
        Withdrawal withdrawal = require(withdrawalNo);
        if (StateMachines.FROZEN.equals(withdrawal.status())) {
            withdrawal = withdrawal.transit(StateMachines.APPROVING);
        }
        withdrawal = withdrawal.transit(StateMachines.APPROVED);
        withdrawals.save(withdrawal);
        return withdrawal;
    }

    /** 结算：用户冻结 -> 提币清算，之后才允许签名与广播 */
    public Withdrawal settle(String withdrawalNo) {
        Withdrawal withdrawal = require(withdrawalNo);
        if (!StateMachines.APPROVED.equals(withdrawal.status())) {
            throw new CustodyException("STATE_INVALID", "提币单未审批通过，不能结算: " + withdrawalNo);
        }
        String bizId = withdrawalNo + "-SETTLE";
        if (!ledger.posted("WITHDRAWAL_SETTLE", bizId)) {
            ledger.post("WITHDRAWAL_SETTLE", bizId, List.of(
                    new Ledger.Entry(LedgerService.userFrozen(withdrawal.userId(), withdrawal.assetCode()),
                            "DEBIT", withdrawal.amount()),
                    new Ledger.Entry(LedgerService.withdrawClearing(withdrawal.assetCode()),
                            "CREDIT", withdrawal.amount())));
        }
        Withdrawal settled = withdrawal.transit(StateMachines.PROCESSING);
        withdrawals.save(settled);
        return settled;
    }

    public Withdrawal attachSigned(String withdrawalNo, Long nonce, String txHash, byte[] rawTx) {
        Withdrawal withdrawal = require(withdrawalNo);
        Withdrawal signed = withdrawal.signed(nonce, txHash, rawTx);
        withdrawals.save(signed);
        return signed;
    }

    /** 链上确认后完成：清算 -> 平台钱包资产 + 手续费收入 */
    public Withdrawal complete(String withdrawalNo, String txHash) {
        Withdrawal withdrawal = require(withdrawalNo);
        if (StateMachines.COMPLETED.equals(withdrawal.status())) {
            return withdrawal;
        }
        BigInteger payout = withdrawal.amount().subtract(withdrawal.fee());
        String bizId = withdrawalNo + "-PAY";
        if (!ledger.posted("WITHDRAWAL_PAY", bizId)) {
            List<Ledger.Entry> entries = new java.util.ArrayList<>();
            entries.add(new Ledger.Entry(LedgerService.withdrawClearing(withdrawal.assetCode()),
                    "DEBIT", payout));
            entries.add(new Ledger.Entry(
                    LedgerService.platformWallet(walletIdOf(withdrawal), withdrawal.assetCode()),
                    "CREDIT", payout));
            if (withdrawal.fee().signum() > 0) {
                entries.add(new Ledger.Entry(LedgerService.withdrawClearing(withdrawal.assetCode()),
                        "DEBIT", withdrawal.fee()));
                entries.add(new Ledger.Entry(LedgerService.feeIncome(withdrawal.assetCode()),
                        "CREDIT", withdrawal.fee()));
            }
            ledger.post("WITHDRAWAL_PAY", bizId, entries);
        }
        Withdrawal completed = withdrawal.transit(StateMachines.COMPLETED);
        withdrawals.save(completed);
        outbox.append("WITHDRAWAL_COMPLETED", withdrawalNo,
                "{\"withdrawalNo\":\"" + withdrawalNo + "\",\"userId\":\"" + withdrawal.userId()
                        + "\",\"txHash\":\"" + txHash + "\"}");
        return completed;
    }

    /** 结算前拒绝：释放冻结资金 */
    public Withdrawal reject(String withdrawalNo, String reason) {
        Withdrawal withdrawal = require(withdrawalNo);
        if (StateMachines.COMPLETED.equals(withdrawal.status())
                || StateMachines.PROCESSING.equals(withdrawal.status())) {
            throw new CustodyException("STATE_INVALID", "已进入处理流程，不能直接拒绝: " + withdrawalNo);
        }
        String bizId = withdrawalNo + "-RELEASE";
        if (!ledger.posted("WITHDRAWAL_RELEASE", bizId)) {
            ledger.post("WITHDRAWAL_RELEASE", bizId, List.of(
                    new Ledger.Entry(LedgerService.userFrozen(withdrawal.userId(), withdrawal.assetCode()),
                            "DEBIT", withdrawal.amount()),
                    new Ledger.Entry(LedgerService.userAvailable(withdrawal.userId(), withdrawal.assetCode()),
                            "CREDIT", withdrawal.amount())));
        }
        Withdrawal rejected = withdrawal.transit(StateMachines.REJECTED);
        withdrawals.save(rejected);
        return rejected;
    }

    /** 已广播后失败：不改账，进入人工对账 */
    public Withdrawal fail(String withdrawalNo, String reason) {
        Withdrawal withdrawal = require(withdrawalNo);
        Withdrawal failed = withdrawal.failed(reason);
        withdrawals.save(failed);
        return failed;
    }

    public Withdrawal require(String withdrawalNo) {
        return withdrawals.find(withdrawalNo)
                .orElseThrow(() -> new CustodyException("WITHDRAWAL_NOT_FOUND", "提币单不存在: " + withdrawalNo));
    }

    public List<Withdrawal> byStatus(String status) {
        return withdrawals.byStatus(status);
    }

    private String walletIdOf(Withdrawal withdrawal) {
        return wallets.byAddress(withdrawal.chain(), withdrawal.fromAddress())
                .map(Wallet::walletId)
                .orElseThrow(() -> new CustodyException("WALLET_NOT_FOUND",
                        "找不到提币出金钱包: " + withdrawal.fromAddress()));
    }

    private static int nativeDecimals(Chain chain, String assetCode) {
        if (assetCode.equals(chain.code())) {
            return chain.nativeDecimals();
        }
        return 6;
    }
}