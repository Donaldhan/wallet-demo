package com.cex.custody.chains.sol;

import com.cex.custody.chains.Base58;
import com.cex.custody.core.chain.AddressCodec;

/**
 * Solana 地址：ed25519 公钥的 base58 表示，无校验和（链上地址即公钥）。
 * 因此派生与校验都只依赖字节长度与 base58 可解码性。
 */
public final class SolAddressCodec implements AddressCodec {

    @Override
    public boolean isValid(String address) {
        return SolPrograms.isValidAddress(address);
    }

    @Override
    public String deriveFromPublicKey(byte[] publicKey) {
        if (publicKey.length != 32) {
            throw new com.cex.custody.core.CustodyException("KEY_INVALID", "Solana 公钥必须为 32 字节");
        }
        return Base58.encode(publicKey);
    }
}