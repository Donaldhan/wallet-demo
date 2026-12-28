package com.cex.custody.core.chain;

/**
 * 地址编解码与校验。不同链规则差异极大，必须由适配器实现，禁止在业务层硬编码。
 */
public interface AddressCodec {

    /** 地址是否合法（含校验和/长度/前缀检查） */
    boolean isValid(String address);

    /** 由公钥派生地址：BTC=bech32(P2WPKH)，ETH=keccak 后 20 字节，SOL=base58(ed25519 pubkey) */
    String deriveFromPublicKey(byte[] publicKey);

    /** 统一小写比较，避免大小写造成重复地址 */
    default String normalize(String address) {
        return address == null ? null : address.trim();
    }
}