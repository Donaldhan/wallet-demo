package com.cex.custody.platform.repository;

import com.cex.custody.core.CustodyException;
import com.cex.custody.platform.domain.Ledger;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 账本仓储。(bizType, bizId) 唯一，保证一个业务动作只记账一次。
 */
public interface LedgerRepository {

    void saveAccount(Ledger.Account account);

    Optional<Ledger.Account> findAccount(String code);

    boolean posted(String bizType, String bizId);

    void saveTransaction(Ledger.Transaction transaction);

    List<Ledger.Transaction> transactions();

    /** 科目余额（按科目性质归一化为「正向余额」） */
    BigInteger balance(String accountCode);

    final class InMemory implements LedgerRepository {
        private final Map<String, Ledger.Account> accounts = new LinkedHashMap<>();
        private final Map<String, Ledger.Transaction> byBiz = new LinkedHashMap<>();
        private final List<Ledger.Transaction> journal = new ArrayList<>();

        @Override
        public synchronized void saveAccount(Ledger.Account account) {
            accounts.put(account.code(), account);
        }

        @Override
        public synchronized Optional<Ledger.Account> findAccount(String code) {
            return Optional.ofNullable(accounts.get(code));
        }

        @Override
        public synchronized boolean posted(String bizType, String bizId) {
            return byBiz.containsKey(bizType + "|" + bizId);
        }

        @Override
        public synchronized void saveTransaction(Ledger.Transaction transaction) {
            String key = transaction.bizType() + "|" + transaction.bizId();
            if (byBiz.containsKey(key)) {
                throw new CustodyException("LEDGER_DUPLICATE", "该业务动作已记账: " + key);
            }
            byBiz.put(key, transaction);
            journal.add(transaction);
        }

        @Override
        public synchronized List<Ledger.Transaction> transactions() {
            return List.copyOf(journal);
        }

        @Override
        public synchronized BigInteger balance(String accountCode) {
            Ledger.Account account = accounts.get(accountCode);
            if (account == null) {
                throw new CustodyException("LEDGER_ACCOUNT_MISSING", "科目不存在: " + accountCode);
            }
            BigInteger balance = BigInteger.ZERO;
            boolean debitIncreases = account.nature() == Ledger.Nature.ASSET;
            for (Ledger.Transaction transaction : journal) {
                for (Ledger.Entry entry : transaction.entries()) {
                    if (!entry.accountCode().equals(accountCode)) {
                        continue;
                    }
                    boolean debit = "DEBIT".equals(entry.direction());
                    boolean increase = debit == debitIncreases;
                    balance = increase ? balance.add(entry.amount()) : balance.subtract(entry.amount());
                }
            }
            return balance;
        }
    }
}