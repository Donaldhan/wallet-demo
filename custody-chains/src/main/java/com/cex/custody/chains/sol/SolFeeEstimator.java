package com.cex.custody.chains.sol;

import com.cex.custody.core.chain.FeeEstimator;
import com.cex.custody.core.chain.TransferRequest;

import java.math.BigInteger;

/**
 * Solana 手续费估算：按签名数固定 5000 lamports/签名。
 * 不计算优先费（Compute Unit Price），需要时由上层在 feeLimit 中体现。
 */
public final class SolFeeEstimator implements FeeEstimator {

    @Override
    public FeeQuote quote(TransferRequest request) {
        BigInteger fee = BigInteger.valueOf(SolTxBuilder.feePerSignature());
        return new FeeQuote(fee, request.feeLimit(), "1 个签名 × 5000 lamports");
    }
}