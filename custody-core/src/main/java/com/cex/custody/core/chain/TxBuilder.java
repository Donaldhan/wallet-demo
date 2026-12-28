package com.cex.custody.core.chain;

import java.util.List;

/**
 * 交易构建与签名回填。构建与签名严格两段式：
 * 构建产出确定性 payload，签名只针对 signPayloads，回填后得到可广播字节。
 */
public interface TxBuilder {

    /** 构建未签名交易；同一请求必须产出完全相同的 payload（可复现） */
    UnsignedTx build(TransferRequest request);

    /** 回填签名，signatures 顺序与 unsigned.signPayloads() 一一对应 */
    byte[] assemble(UnsignedTx unsigned, List<byte[]> signatures);
}