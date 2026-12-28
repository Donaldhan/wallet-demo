package com.cex.custody.platform.domain;

import com.cex.custody.core.Chain;
import com.cex.custody.core.StateMachines;

import java.math.BigInteger;

/**
 * 提币订单。业务状态与链上交易状态分离：
 * PROCESSING 表示「已结算并交给广播器」，不代表链上已成功。
 */
public record Withdrawal(String withdrawalNo, String clientRequestId, String userId,
                         Chain chain, String assetCode, String fromAddress, String toAddress,
                         BigInteger amount, BigInteger fee, String contractAddress, int tokenDecimals,
                         String status, Long nonce, String txHash, byte[] signedTx, String failReason) {

    public Withdrawal transit(String next) {
        StateMachines.require(StateMachines.Kind.WITHDRAWAL, status, next);
        return new Withdrawal(withdrawalNo, clientRequestId, userId, chain, assetCode, fromAddress, toAddress,
                amount, fee, contractAddress, tokenDecimals, next, nonce, txHash, signedTx, failReason);
    }

    public Withdrawal signed(Long assignedNonce, String hash, byte[] raw) {
        return new Withdrawal(withdrawalNo, clientRequestId, userId, chain, assetCode, fromAddress, toAddress,
                amount, fee, contractAddress, tokenDecimals, status, assignedNonce, hash, raw, failReason);
    }

    public Withdrawal failed(String reason) {
        StateMachines.require(StateMachines.Kind.WITHDRAWAL, status, StateMachines.FAILED);
        return new Withdrawal(withdrawalNo, clientRequestId, userId, chain, assetCode, fromAddress, toAddress,
                amount, fee, contractAddress, tokenDecimals, StateMachines.FAILED, nonce, txHash, signedTx, reason);
    }

    /** 链上实际收款金额 = 提币金额 - 手续费 */
    public BigInteger payout() {
        return amount.subtract(fee);
    }
}