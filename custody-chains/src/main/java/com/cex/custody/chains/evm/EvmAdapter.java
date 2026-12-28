package com.cex.custody.chains.evm;

import com.cex.custody.core.Chain;
import com.cex.custody.core.chain.AddressCodec;
import com.cex.custody.core.chain.ChainAdapter;
import com.cex.custody.core.chain.FeeEstimator;
import com.cex.custody.core.chain.TxBuilder;
import com.cex.custody.core.chain.TxDecoder;

/**
 * EVM 链适配器。新增 EVM 兼容链（BSC/Polygon）只需换 chainId 与原生资产编码。
 */
public final class EvmAdapter implements ChainAdapter {

    private final EvmAddressCodec addressCodec = new EvmAddressCodec();
    private final EvmTxBuilder txBuilder;
    private final EvmTxDecoder txDecoder = new EvmTxDecoder(new EvmAddressCodec());
    private final EvmFeeEstimator feeEstimator = new EvmFeeEstimator();
    private final long chainId;
    private final String nativeAssetCode;

    public EvmAdapter(long chainId, String nativeAssetCode) {
        this.chainId = chainId;
        this.nativeAssetCode = nativeAssetCode;
        this.txBuilder = new EvmTxBuilder(addressCodec, chainId);
    }

    public long chainId() {
        return chainId;
    }

    @Override
    public Chain chain() {
        return Chain.ETH;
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
        return nativeAssetCode;
    }
}