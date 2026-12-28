package com.cex.custody.chains.evm;

import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.FeeEstimator;
import com.cex.custody.core.chain.TransferRequest;

import java.math.BigInteger;

/**
 * EVM 手续费估算：gasLimit × maxFeePerGas。
 * 由于手续费上限由业务给定，这里在给定上限内反推 gasPrice，保证预估费用不超限。
 */
public final class EvmFeeEstimator implements FeeEstimator {

    private static final BigInteger NATIVE_GAS_LIMIT = BigInteger.valueOf(21_000);
    private static final BigInteger TOKEN_GAS_LIMIT = BigInteger.valueOf(65_000);

    @Override
    public FeeQuote quote(TransferRequest request) {
        BigInteger gasLimit = request.isNativeAsset() ? NATIVE_GAS_LIMIT : TOKEN_GAS_LIMIT;
        BigInteger feeLimit = request.feeLimit() == null ? BigInteger.ZERO : request.feeLimit();
        BigInteger maxFeePerGas = feeLimit.divide(gasLimit);
        if (maxFeePerGas.signum() <= 0) {
            throw new CustodyException("FEE_LIMIT_EXCEEDED",
                    "手续费上限 " + feeLimit + " 无法覆盖 gasLimit " + gasLimit + " 的任意 gasPrice");
        }
        return new FeeQuote(gasLimit.multiply(maxFeePerGas), feeLimit,
                "gasLimit=" + gasLimit + "，gasPrice=" + maxFeePerGas + " wei（来自手续费上限）");
    }
}