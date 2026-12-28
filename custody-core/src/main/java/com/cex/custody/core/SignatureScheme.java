package com.cex.custody.core;

/**
 * 签名算法族。决定 MPC 使用哪套阈值签名协议。
 */
public enum SignatureScheme {
    /** secp256k1 ECDSA：BTC / ETH */
    ECDSA_SECP256K1,
    /** Ed25519 EdDSA：SOL */
    EDDSA_ED25519;

    public static SignatureScheme of(Chain chain) {
        return chain == Chain.SOL ? EDDSA_ED25519 : ECDSA_SECP256K1;
    }
}