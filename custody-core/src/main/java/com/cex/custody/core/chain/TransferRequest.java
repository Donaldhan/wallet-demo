package com.cex.custody.core.chain;

import java.math.BigInteger;
import java.util.List;

/**
 * 链无关的转账请求，由业务层构造，链适配器负责翻译为具体交易格式。
 *
 * @param chain             链
 * @param assetCode         业务资产编码
 * @param fromAddress       出金地址
 * @param toAddress         收款地址
 * @param amount            转账金额（原始最小单位），不含手续费
 * @param feeLimit          手续费上限（原始最小单位）
 * @param nonce             EVM nonce；BTC/SOL 可为 null
 * @param contractAddress   Token 合约 / SPL mint；原生资产为 null
 * @param tokenDecimals     Token 精度
 * @param memo              SOL Memo / 其他链忽略
 * @param recentBlockhash   SOL recent blockhash（来自 wallet_blockhash），其他链为 null
 * @param utxos             BTC 必须提供可用 UTXO
 * @param fromPublicKey     出金地址对应公钥（33B 压缩 / 32B ed25519），用于生成 scriptPubKey 与 ATA
 */
public record TransferRequest(
        com.cex.custody.core.Chain chain,
        String assetCode,
        String fromAddress,
        String toAddress,
        BigInteger amount,
        BigInteger feeLimit,
        Long nonce,
        String contractAddress,
        int tokenDecimals,
        String memo,
        String recentBlockhash,
        List<UtxoRef> utxos,
        byte[] fromPublicKey) {

    public boolean isNativeAsset() {
        return contractAddress == null || contractAddress.isBlank();
    }
}