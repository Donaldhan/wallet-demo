package com.cex.custody.chains.sol;

import com.cex.custody.core.Chain;
import com.cex.custody.core.chain.AddressCodec;
import com.cex.custody.core.chain.ChainAdapter;
import com.cex.custody.core.chain.FeeEstimator;
import com.cex.custody.core.chain.TxBuilder;
import com.cex.custody.core.chain.TxDecoder;

/**
 * Solana 链适配器：v0 版本化交易 + Ed25519 单签（阈值签名由 custody-mpc 提供）。
 */
public final class SolAdapter implements ChainAdapter {

    private final SolAddressCodec addressCodec = new SolAddressCodec();
    private final SolTxBuilder txBuilder = new SolTxBuilder(addressCodec);
    private final SolTxDecoder txDecoder = new SolTxDecoder(addressCodec);
    private final SolFeeEstimator feeEstimator = new SolFeeEstimator();

    @Override
    public Chain chain() {
        return Chain.SOL;
    }

    @Override
    public AddressCodec addressCodec() {
        return addressCodec;
    }

    @Override
    public TxBuilder txBuilder() {
        return txBuilder;
    }

    @Override
    public TxDecoder txDecoder() {
        return txDecoder;
    }

    @Override
    public FeeEstimator feeEstimator() {
        return feeEstimator;
    }

    @Override
    public String nativeAssetCode() {
        return "SOL";
    }
}