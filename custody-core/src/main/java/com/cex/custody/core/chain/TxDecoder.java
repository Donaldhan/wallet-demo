package com.cex.custody.core.chain;

/**
 * 交易解码器。签名平台收到业务 payload 后必须自己解析一遍，
 * 与业务订单逐字段比对，任何不一致都拒绝签名。
 */
public interface TxDecoder {

    /** 解析未签名 payload，用于与业务意图比对 */
    DecodedTx decodeUnsigned(byte[] payload);

    /** 解析已签名原始交易并验签 */
    DecodedTx decodeSigned(byte[] rawTx);
}