package com.cex.custody.core.chain;

import com.cex.custody.core.Chain;
import com.cex.custody.core.Hashing;
import com.cex.custody.core.SignatureScheme;

import java.util.List;
import java.util.Map;

/**
 * 未签名交易。payload 是对外可审计的规范表示：
 * BTC = PSBT 序列化字节，EVM = 未签名 RLP，SOL = 编译后的 Message 字节。
 *
 * signPayloads 是真正送入签名算法的字节：
 * BTC = 每个输入一个 32 字节 BIP-143 sighash；
 * EVM = 32 字节 keccak(RLP(unsigned))；
 * SOL = 完整 Message 字节（Ed25519 直接签消息）。
 */
public record UnsignedTx(
        Chain chain,
        String format,
        byte[] payload,
        List<byte[]> signPayloads,
        SignatureScheme scheme,
        Map<String, String> meta) {

    /** 业务绑定摘要：签名平台独立重算后必须与业务订单摘要一致 */
    public String txDigestHex() {
        return Hashing.sha256Hex(payload);
    }
}