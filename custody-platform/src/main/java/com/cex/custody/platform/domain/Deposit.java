package com.cex.custody.platform.domain;

import com.cex.custody.core.StateMachines;

import java.math.BigInteger;

/**
 * 充值域模型。事件与订单分离：事件是链上事实，订单是入账状态机。
 */
public final class Deposit {

    /** 链上原始事件，(chainCode, txHash, eventIndex, assetCode) 唯一 */
    public record Event(long id, String chainCode, String txHash, int eventIndex,
                        String fromAddress, String toAddress, String assetCode, String contractAddress,
                        BigInteger amount, long blockHeight, String blockHash, String status) {
    }

    /** 充值订单，一个事件生成一个订单 */
    public record Order(String depositNo, String chainCode, String txHash, int eventIndex,
                        String assetCode, String toAddress, BigInteger amount,
                        int confirmations, int requiredConfirmations, String status) {

        public Order withConfirmations(int value) {
            return new Order(depositNo, chainCode, txHash, eventIndex, assetCode, toAddress,
                    amount, value, requiredConfirmations, status);
        }

        public Order transit(String next) {
            StateMachines.require(StateMachines.Kind.DEPOSIT, status, next);
            return new Order(depositNo, chainCode, txHash, eventIndex, assetCode, toAddress,
                    amount, confirmations, requiredConfirmations, next);
        }

        public boolean confirmed() {
            return confirmations >= requiredConfirmations;
        }
    }
}