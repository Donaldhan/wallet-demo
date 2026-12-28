package com.cex.custody.chains.btc;

import com.cex.custody.core.chain.FeeEstimator;
import com.cex.custody.core.chain.TransferRequest;

import java.math.BigInteger;

/**
 * BTC 手续费估算：按虚拟字节数 × 费率（sat/vB）。
 * 估算只用于限额判断，最终费用以签名交易解码结果为准。
 */
public final class BtcFeeEstimator implements FeeEstimator {

    /** P2WPKH 输入约 68 vB，P2WPKH/P2PKH 输出约 31/34 vB */
    private static final int TX_OVERHEAD_VB = 11;
    private static final int INPUT_VB = 68;
    private static final int OUTPUT_VB = 31;

    private final int feeRateSatPerVb;

    public BtcFeeEstimator(int feeRateSatPerVb) {
        if (feeRateSatPerVb <= 0) {
            throw new IllegalArgumentException("费率必须为正: " + feeRateSatPerVb);
        }
        this.feeRateSatPerVb = feeRateSatPerVb;
    }

    @Override
    public FeeQuote quote(TransferRequest request) {
        int inputs = request.utxos() == null || request.utxos().isEmpty() ? 1 : request.utxos().size();
        // 预留找零输出：宁可高估费用，不可低估导致交易卡在内存池
        int outputs = 2;
        int vsize = TX_OVERHEAD_VB + INPUT_VB * inputs + OUTPUT_VB * outputs;
        BigInteger fee = BigInteger.valueOf((long) vsize * feeRateSatPerVb);
        return new FeeQuote(fee, request.feeLimit(), "vsize≈" + vsize + "vB，费率 " + feeRateSatPerVb + " sat/vB");
    }

    public int feeRate() {
        return feeRateSatPerVb;
    }
}