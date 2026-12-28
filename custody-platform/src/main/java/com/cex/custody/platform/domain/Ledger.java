package com.cex.custody.platform.domain;

import com.cex.custody.core.CustodyException;

import java.math.BigInteger;
import java.util.List;

/**
 * 复式记账模型。
 * 每种科目有固定借贷性质，余额由分录实时归集，不单独维护可写余额字段。
 */
public final class Ledger {

    public enum Nature {
        /** 资产类：借方记增 */
        ASSET,
        /** 负债类：贷方记增（用户权益） */
        LIABILITY,
        /** 权益类：贷方记增（手续费收入） */
        EQUITY
    }

    public record Account(String code, Nature nature, String assetCode, String ownerRef) {
    }

    /** direction 只能是 DEBIT 或 CREDIT */
    public record Entry(String accountCode, String direction, BigInteger amount) {
        public Entry {
            if (!"DEBIT".equals(direction) && !"CREDIT".equals(direction)) {
                throw new CustodyException("LEDGER_INVALID", "非法分录方向: " + direction);
            }
            if (amount == null || amount.signum() <= 0) {
                throw new CustodyException("LEDGER_INVALID", "分录金额必须为正: " + amount);
            }
        }
    }

    public record Transaction(String ledgerTxNo, String bizType, String bizId, List<Entry> entries) {
        public Transaction {
            entries = List.copyOf(entries);
        }

        public BigInteger debitTotal() {
            return entries.stream().filter(e -> "DEBIT".equals(e.direction()))
                    .map(Entry::amount).reduce(BigInteger.ZERO, BigInteger::add);
        }

        public BigInteger creditTotal() {
            return entries.stream().filter(e -> "CREDIT".equals(e.direction()))
                    .map(Entry::amount).reduce(BigInteger.ZERO, BigInteger::add);
        }
    }
}