package com.cex.custody.platform.service;

import com.cex.custody.core.Chain;
import com.cex.custody.core.Ids;
import com.cex.custody.core.StateMachines;
import com.cex.custody.core.chain.ChainScanner;
import com.cex.custody.platform.PlatformConfig;
import com.cex.custody.platform.domain.Deposit;
import com.cex.custody.platform.domain.Ledger;
import com.cex.custody.platform.domain.Wallet;
import com.cex.custody.platform.repository.DepositRepository;
import com.cex.custody.platform.repository.OutboxRepository;
import com.cex.custody.platform.repository.WalletRepository;

import java.util.List;

/**
 * 充值服务。
 *
 * 扫描 -> deposit_event（链上事实）-> deposit_order（入账状态机）
 *      -> 确认数达标 -> 同一临界区完成「状态 + 记账 + Outbox」
 */
public final class DepositService {

    private final DepositRepository deposits;
    private final LedgerService ledger;
    private final OutboxRepository outbox;
    private final WalletRepository wallets;
    private final PlatformConfig config;

    public DepositService(DepositRepository deposits, LedgerService ledger,
                          OutboxRepository outbox, WalletRepository wallets, PlatformConfig config) {
        this.deposits = deposits;
        this.ledger = ledger;
        this.outbox = outbox;
        this.wallets = wallets;
        this.config = config;
    }

    /** @return true 表示本次扫描新增了充值事件 */
    public boolean ingest(ChainScanner.RawChainEvent event) {
        if (event.utxoSpend()) {
            // UTXO 消费不是充值：只影响 UTXO 台账，由扫描器单独处理
            return false;
        }
        Chain chain = Chain.of(event.chainCode());
        Wallet wallet = wallets.byAddress(chain, event.toAddress()).orElse(null);
        if (wallet == null || !wallet.isDepositAddress()) {
            // 与平台地址无关的转账不进入充值域
            return false;
        }
        Deposit.Event entity = new Deposit.Event(0, event.chainCode(), event.txHash(), event.eventIndex(),
                event.fromAddress(), event.toAddress(), event.assetCode(), event.contractAddress(),
                event.amount(), event.blockHeight(), event.blockHash(), StateMachines.DETECTED);
        if (!deposits.insertEvent(entity)) {
            return false;
        }
        int required = config.confirmations(chain);
        String depositNo = Ids.next("DEP");
        deposits.saveOrder(new Deposit.Order(depositNo, event.chainCode(), event.txHash(), event.eventIndex(),
                event.assetCode(), event.toAddress(), event.amount(), 0, required, StateMachines.DETECTED));
        return true;
    }

    /** 推进确认数并在达标时入账；返回本次入账数量 */
    public int refresh(String chainCode, long chainHeight) {
        int credited = 0;
        List<Deposit.Order> orders = deposits.allOrders();
        for (Deposit.Order order : orders) {
            if (!order.chainCode().equals(chainCode)) {
                continue;
            }
            if (StateMachines.CREDITED.equals(order.status())
                    || StateMachines.ORPHANED.equals(order.status())
                    || StateMachines.REJECTED.equals(order.status())) {
                continue;
            }
            Deposit.Event event = deposits.findEvent(order.chainCode(), order.txHash(),
                    order.eventIndex(), order.assetCode()).orElse(null);
            if (event == null) {
                continue;
            }
            int confirmations = (int) Math.max(0, chainHeight - event.blockHeight() + 1);
            Deposit.Order updated = order.withConfirmations(confirmations);
            if (StateMachines.DETECTED.equals(updated.status()) && confirmations > 0) {
                updated = updated.transit(StateMachines.CONFIRMING);
            }
            if (StateMachines.CONFIRMING.equals(updated.status()) && updated.confirmed()) {
                updated = updated.transit(StateMachines.CONFIRMED);
            }
            deposits.saveOrder(updated);
            if (StateMachines.CONFIRMED.equals(updated.status())) {
                credit(updated);
                credited++;
            }
        }
        return credited;
    }

    /**
     * 入账：状态推进 + 记账 + Outbox 必须在同一临界区，
     * 若中途失败则整体不生效（数据库实现对应同一本地事务）。
     */
    private void credit(Deposit.Order order) {
        if (ledger.posted("DEPOSIT", order.depositNo())) {
            return;
        }
        Wallet wallet = wallets.byAddress(Chain.of(order.chainCode()), order.toAddress()).orElseThrow();
        String userId = wallet.ownerRef();
        String asset = order.assetCode();

        ledger.ensureUserAccounts(userId, asset);
        ledger.ensurePlatformAccounts(wallet.walletId(), asset);

        ledger.post("DEPOSIT", order.depositNo(), List.of(
                new Ledger.Entry(LedgerService.platformWallet(wallet.walletId(), asset), "DEBIT", order.amount()),
                new Ledger.Entry(LedgerService.userAvailable(userId, asset), "CREDIT", order.amount())));

        deposits.saveOrder(order.transit(StateMachines.CREDITED));
        outbox.append("DEPOSIT_CREDITED", order.depositNo(),
                "{\"depositNo\":\"" + order.depositNo() + "\",\"userId\":\"" + userId
                        + "\",\"asset\":\"" + asset + "\",\"amount\":\"" + order.amount() + "\"}");
    }

    public List<Deposit.Order> orders() {
        return deposits.allOrders();
    }

    /**
     * 重组回滚：先按高度失效订单，再删除可重扫事件。
     * 顺序不能反：失效判断依赖事件里的 blockHeight。
     *
     * @return 受影响的订单数
     */
    public int rollback(String chainCode, long fromHeight) {
        int affected = deposits.markOrphanedAbove(chainCode, fromHeight);
        deposits.deleteEventsAbove(chainCode, fromHeight);
        return affected;
    }
}