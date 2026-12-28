package com.cex.custody.platform.service;

import com.cex.custody.core.CustodyException;
import com.cex.custody.core.Ids;
import com.cex.custody.core.StateMachines;
import com.cex.custody.platform.domain.Consolidation;
import com.cex.custody.platform.domain.Ledger;
import com.cex.custody.platform.repository.ConsolidationRepository;

import java.math.BigInteger;
import java.util.List;

/**
 * 归集服务。归集是平台钱包之间的资产迁移，不改变任何用户权益：
 * 只产生「充值地址钱包 -> 在途 -> 热钱包」的平台内部资产分录。
 *
 * 状态机与 StateMachines.Kind.CONSOLIDATION 完全一致，Gas 不足时停在 WAITING_GAS。
 */
public final class ConsolidationService {

    private final ConsolidationRepository consolidations;
    private final LedgerService ledger;

    public ConsolidationService(ConsolidationRepository consolidations, LedgerService ledger) {
        this.consolidations = consolidations;
        this.ledger = ledger;
    }

    /**
     * 建单并推进到 READY_TO_SIGN。
     *
     * @param gasSufficient Token 归集时原生币是否足够支付手续费
     */
    public Consolidation open(String assetCode, String fromWalletId, String toWalletId,
                              String fromAddress, String toAddress, BigInteger amount, BigInteger fee,
                              String chainCode, boolean gasSufficient) {
        String consolidationNo = Ids.next("CS");
        ledger.ensurePlatformAccounts(fromWalletId, assetCode);
        ledger.ensurePlatformAccounts(toWalletId, assetCode);

        BigInteger available = ledger.balance(LedgerService.platformWallet(fromWalletId, assetCode));
        if (available.compareTo(amount) < 0) {
            throw new CustodyException("CONSOLIDATION_INSUFFICIENT",
                    "归集来源余额不足：可用 " + available + "，需要 " + amount);
        }

        Consolidation order = new Consolidation(consolidationNo, chainCode, assetCode,
                fromWalletId, toWalletId, fromAddress, toAddress, amount, fee, "NORMAL",
                StateMachines.CREATED, null);
        order = order.transit(StateMachines.CHECKING_BALANCE);
        order = order.transit(StateMachines.CHECKING_FEE);
        if (!gasSufficient) {
            order = order.transit(StateMachines.WAITING_GAS);
            consolidations.save(order);
            return order;
        }
        order = order.transit(StateMachines.READY_TO_SIGN);
        consolidations.save(order);
        return order;
    }

    /** Gas 补充到位后放行 */
    public Consolidation gasFunded(String consolidationNo) {
        Consolidation ready = require(consolidationNo).transit(StateMachines.READY_TO_SIGN);
        consolidations.save(ready);
        return ready;
    }

    public Consolidation signing(String consolidationNo) {
        Consolidation signing = require(consolidationNo).transit(StateMachines.SIGNING);
        consolidations.save(signing);
        return signing;
    }

    /** 广播成功：净额转入在途、链上手续费计入费用，来源钱包余额正好减少 amount */
    public Consolidation broadcast(String consolidationNo, String txHash) {
        Consolidation order = require(consolidationNo);
        Consolidation updated = order.transit(StateMachines.BROADCASTING).mined(txHash);
        BigInteger net = net(updated);

        String bizId = consolidationNo + "-INFLIGHT";
        if (!ledger.posted("CONSOLIDATION_INFLIGHT", bizId)) {
            ledger.post("CONSOLIDATION_INFLIGHT", bizId, List.of(
                    new Ledger.Entry(LedgerService.consolidationInFlight(updated.assetCode()),
                            "DEBIT", net),
                    new Ledger.Entry(LedgerService.platformWallet(updated.fromWalletId(), updated.assetCode()),
                            "CREDIT", net)));
        }
        if (updated.fee().signum() > 0) {
            String feeBizId = consolidationNo + "-FEE";
            if (!ledger.posted("CONSOLIDATION_FEE", feeBizId)) {
                ledger.ensureAccount(LedgerService.feeExpense(updated.assetCode()),
                        Ledger.Nature.ASSET, updated.assetCode(), "PLATFORM");
                ledger.post("CONSOLIDATION_FEE", feeBizId, List.of(
                        new Ledger.Entry(LedgerService.feeExpense(updated.assetCode()), "DEBIT", updated.fee()),
                        new Ledger.Entry(
                                LedgerService.platformWallet(updated.fromWalletId(), updated.assetCode()),
                                "CREDIT", updated.fee())));
            }
        }
        updated = updated.transit(StateMachines.PENDING_CONFIRMATION);
        consolidations.save(updated);
        return updated;
    }

    /** 链上确认：在途资产落到目标钱包 */
    public Consolidation confirm(String consolidationNo) {
        Consolidation order = require(consolidationNo);
        Consolidation updated = order.transit(StateMachines.SUCCESS);
        String bizId = consolidationNo + "-SETTLED";
        if (!ledger.posted("CONSOLIDATION_SETTLED", bizId)) {
            ledger.post("CONSOLIDATION_SETTLED", bizId, List.of(
                    new Ledger.Entry(LedgerService.platformWallet(updated.toWalletId(), updated.assetCode()),
                            "DEBIT", net(updated)),
                    new Ledger.Entry(LedgerService.consolidationInFlight(updated.assetCode()),
                            "CREDIT", net(updated))));
        }
        consolidations.save(updated);
        return updated;
    }

    /** 链上实际转账金额 = 归集金额 - 手续费 */
    private static BigInteger net(Consolidation consolidation) {
        return consolidation.amount().subtract(consolidation.fee());
    }

    public Consolidation require(String consolidationNo) {
        return consolidations.find(consolidationNo)
                .orElseThrow(() -> new CustodyException("CONSOLIDATION_NOT_FOUND",
                        "归集单不存在: " + consolidationNo));
    }

    public List<Consolidation> byStatus(String status) {
        return consolidations.byStatus(status);
    }

    public List<Consolidation> all() {
        return consolidations.all();
    }
}