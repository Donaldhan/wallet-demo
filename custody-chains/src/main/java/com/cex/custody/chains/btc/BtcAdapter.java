package com.cex.custody.chains.btc;

import com.cex.custody.chains.Secp256k1;
import com.cex.custody.core.Chain;
import com.cex.custody.core.SignatureScheme;
import com.cex.custody.core.chain.AddressCodec;
import com.cex.custody.core.chain.ChainAdapter;
import com.cex.custody.core.chain.FeeEstimator;
import com.cex.custody.core.chain.TxBuilder;
import com.cex.custody.core.chain.TxDecoder;
import org.bitcoinj.params.MainNetParams;
import org.bitcoinj.params.TestNet3Params;

/**
 * BTC 链适配器装配。主网/测试网通过构造参数切换，业务层无感。
 */
public final class BtcAdapter implements ChainAdapter {

    private final BtcAddressCodec addressCodec;
    private final BtcTxBuilder txBuilder;
    private final BtcTxDecoder txDecoder;
    private final BtcFeeEstimator feeEstimator;
    private final SignatureScheme scheme = SignatureScheme.of(Chain.BTC);

    public BtcAdapter(BtcFeeEstimator feeEstimator, BtcTxDecoder.PrevoutValueSource prevoutSource, boolean mainnet) {
        this.addressCodec = new BtcAddressCodec(mainnet ? MainNetParams.get() : TestNet3Params.get());
        this.feeEstimator = feeEstimator;
        this.txBuilder = new BtcTxBuilder(addressCodec, feeEstimator);
        this.txDecoder = new BtcTxDecoder(addressCodec, prevoutSource);
    }

    public BtcAddressCodec btcAddressCodec() {
        return addressCodec;
    }

    public SignatureScheme scheme() {
        return scheme;
    }

    @Override
    public Chain chain() {
        return Chain.BTC;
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
        return "BTC";
    }

    /** 校验 33 字节压缩公钥是否落在 secp256k1 上 */
    public static boolean validPublicKey(byte[] pubKey) {
        if (pubKey == null || pubKey.length != 33) {
            return false;
        }
        try {
            Secp256k1.CURVE.getCurve().decodePoint(pubKey);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}