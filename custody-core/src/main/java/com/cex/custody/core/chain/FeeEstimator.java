package com.cex.custody.core.chain;

import java.math.BigInteger;

/**
 * 手续费估算。估算值仅用于风控与限额判断，实际费用以签名交易解码结果为准。
 */
public interface FeeEstimator {

    record FeeQuote(BigInteger estimatedFee, BigInteger feeLimit, String note) {
    }

    FeeQuote quote(TransferRequest request);
}