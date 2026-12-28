package com.cex.custody.core.chain;

import com.cex.custody.core.Chain;

import java.math.BigInteger;
import java.util.Map;

/**
 * 独立解码结果。签名平台与风控只信任本对象，绝不信任业务系统传入的摘要。
 *
 * @param signatureValid  签名是否有效（未签名交易解析时为 false）
 * @param amount          对外转账金额，不含找零；BTC 取非找零输出
 * @param fee             实际手续费
 * @param contractAddress Token 合约 / SPL mint，原生资产为 null
 */
public record DecodedTx(
        Chain chain,
        String format,
        String txHash,
        boolean signatureValid,
        String fromAddress,
        String toAddress,
        BigInteger amount,
        BigInteger fee,
        Long nonce,
        Long chainId,
        String contractAddress,
        String memo,
        Map<String, String> meta) {

    public DecodedTx {
        meta = meta == null ? Map.of() : Map.copyOf(meta);
    }
}