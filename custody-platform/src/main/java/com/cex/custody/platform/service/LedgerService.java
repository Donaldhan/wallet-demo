package com.cex.custody.platform.service;

import com.cex.custody.core.CustodyException;
import com.cex.custody.core.Ids;
import com.cex.custody.platform.domain.Ledger;
import com.cex.custody.platform.repository.LedgerRepository;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 复式记账服务。三条硬约束：
 *   1. 借贷合计必须相等
 *   2. 任何科目记账后余额不得为负（超发/透支直接拒绝）
 *   3. (bizType, bizId) 唯一，同一业务动作只记账一次
 */
public final class LedgerService {

    private final LedgerRepository repository;

    public LedgerService(LedgerRepository repository) {
        this.repository = repository;
    }

    // ------------------------------------------------------------ 科目编码

    public static String userAvailable(String userId, String asset) {
        return "USER:" + userId + ":" + asset + ":AVAILABLE";
    }

    public static String userFrozen(String userId, String asset) {
        return "USER:" + userId + ":" + asset + ":FROZEN";
    }

    public static String platformWallet(String walletId, String asset) {
        return "PLATFORM:WALLET:" + walletId + ":" + asset;
    }

    public static String withdrawClearing(String asset) {
        return "PLATFORM:WITHDRAW_CLEARING:" + asset;
    }

    public static String consolidationInFlight(String asset) {
        return "PLATFORM:CONSOLIDATION_IN_FLIGHT:" + asset;
    }

    public static String feeIncome(String asset) {
        return "INCOME:FEE:" + asset;
    }

    /** 链上手续费支出科目（资产类，借方记增） */
    public static String feeExpense(String asset) {
        return "EXPENSE:CHAIN_FEE:" + asset;
    }

    public void ensureAccount(String code, Ledger.Nature nature, String assetCode, String ownerRef) {
        repository.saveAccount(new Ledger.Account(code, nature, assetCode, ownerRef));
    }

    public void ensureUserAccounts(String userId, String asset) {
        ensureAccount(userAvailable(userId, asset), Ledger.Nature.LIABILITY, asset, userId);
        ensureAccount(userFrozen(userId, asset), Ledger.Nature.LIABILITY, asset, userId);
    }

    public void ensurePlatformAccounts(String walletId, String asset) {
        ensureAccount(platformWallet(walletId, asset), Ledger.Nature.ASSET, asset, walletId);
        ensureAccount(withdrawClearing(asset), Ledger.Nature.LIABILITY, asset, "PLATFORM");
        ensureAccount(consolidationInFlight(asset), Ledger.Nature.ASSET, asset, "PLATFORM");
        ensureAccount(feeIncome(asset), Ledger.Nature.EQUITY, asset, "PLATFORM");
    }

    public BigInteger balance(String accountCode) {
        return repository.balance(accountCode);
    }

    public boolean posted(String bizType, String bizId) {
        return repository.posted(bizType, bizId);
    }

    /**
     * 记账。调用方需保证在同一临界区内完成「业务状态变更 + 记账」，
     * 数据库实现下二者应在同一个本地事务中。
     */
    public Ledger.Transaction post(String bizType, String bizId, List<Ledger.Entry> entries) {
        Ledger.Transaction transaction = new Ledger.Transaction(
                Ids.next("LTX"), bizType, bizId, entries);

        if (!transaction.debitTotal().equals(transaction.creditTotal())) {
            throw new CustodyException("LEDGER_UNBALANCED",
                    "借贷不平：借 " + transaction.debitTotal() + " 贷 " + transaction.creditTotal());
        }
        if (transaction.debitTotal().signum() == 0) {
            throw new CustodyException("LEDGER_INVALID", "记账金额不能为 0");
        }
        if (repository.posted(bizType, bizId)) {
            throw new CustodyException("LEDGER_DUPLICATE", "该业务动作已记账: " + bizType + "/" + bizId);
        }

        Map<String, BigInteger> deltas = new LinkedHashMap<>();
        for (Ledger.Entry entry : entries) {
            Ledger.Account account = repository.findAccount(entry.accountCode())
                    .orElseThrow(() -> new CustodyException("LEDGER_ACCOUNT_MISSING",
                            "科目不存在: " + entry.accountCode()));
            boolean debit = "DEBIT".equals(entry.direction());
            boolean increases = debit == (account.nature() == Ledger.Nature.ASSET);
            BigInteger delta = increases ? entry.amount() : entry.amount().negate();
            deltas.merge(entry.accountCode(), delta, BigInteger::add);
        }
        for (Map.Entry<String, BigInteger> delta : deltas.entrySet()) {
            BigInteger after = repository.balance(delta.getKey()).add(delta.getValue());
            if (after.signum() < 0) {
                throw new CustodyException("LEDGER_INSUFFICIENT_BALANCE",
                        "科目 " + delta.getKey() + " 记账后余额为负：" + after);
            }
        }
        repository.saveTransaction(transaction);
        return transaction;
    }

    /** 便捷构造：借方多条 + 贷方多条 */
    public static List<Ledger.Entry> entries(List<String> debitAccounts, List<String> creditAccounts,
                                            BigInteger amount) {
        List<Ledger.Entry> entries = new ArrayList<>();
        for (String account : debitAccounts) {
            entries.add(new Ledger.Entry(account, "DEBIT", amount));
        }
        for (String account : creditAccounts) {
            entries.add(new Ledger.Entry(account, "CREDIT", amount));
        }
        return entries;
    }
}