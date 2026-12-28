package com.cex.custody.platform.domain;

import com.cex.custody.core.StateMachines;

import java.math.BigInteger;

/**
 * 归集订单。归集不改变用户权益，只做平台钱包之间的资产迁移。
 * 状态机与 StateMachines.Kind.CONSOLIDATION 完全一致。
 */
public record Consolidation(String consolidationNo, String chainCode, String assetCode,
                            String fromWalletId, String toWalletId,
                            String fromAddress, String toAddress,
                            BigInteger amount, BigInteger fee, String orderType,
                            String status, String txHash) {

    public Consolidation transit(String next) {
        StateMachines.require(StateMachines.Kind.CONSOLIDATION, status, next);
        return new Consolidation(consolidationNo, chainCode, assetCode, fromWalletId, toWalletId,
                fromAddress, toAddress, amount, fee, orderType, next, txHash);
    }

    public Consolidation mined(String hash) {
        return new Consolidation(consolidationNo, chainCode, assetCode, fromWalletId, toWalletId,
                fromAddress, toAddress, amount, fee, orderType, status, hash);
    }
}