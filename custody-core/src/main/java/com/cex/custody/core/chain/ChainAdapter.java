package com.cex.custody.core.chain;

import com.cex.custody.core.Chain;

/**
 * 一条链的全部能力聚合。ChainRegistry 按 chain_code 路由，
 * 新增链只需实现本接口，不改动任何业务代码。
 */
public interface ChainAdapter {

    Chain chain();

    AddressCodec addressCodec();

    TxBuilder txBuilder();

    TxDecoder txDecoder();

    FeeEstimator feeEstimator();

    /** 原生资产编码，与 asset.asset_code 对应 */
    String nativeAssetCode();
}