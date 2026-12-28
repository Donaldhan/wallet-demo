package com.cex.custody.chains.btc;

import com.cex.custody.chains.Bytes;
import com.cex.custody.chains.Digests;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.AddressCodec;
import org.bitcoinj.core.AddressFormatException;
import org.bitcoinj.core.LegacyAddress;
import org.bitcoinj.core.NetworkParameters;
import org.bitcoinj.core.SegwitAddress;

/**
 * BTC 地址编解码：以 bech32（P2WPKH）为主，兼容 P2PKH。
 * 地址格式校验交给 bitcoinj，避免自实现 bech32 校验和时出错。
 */
public final class BtcAddressCodec implements AddressCodec {

    private final NetworkParameters params;

    public BtcAddressCodec(NetworkParameters params) {
        this.params = params;
    }

    public NetworkParameters params() {
        return params;
    }

    @Override
    public boolean isValid(String address) {
        if (address == null || address.isBlank()) {
            return false;
        }
        try {
            if (address.startsWith("bc1") || address.startsWith("tb1") || address.startsWith("bcrt1")) {
                SegwitAddress.fromBech32(params, address);
                return true;
            }
            LegacyAddress.fromBase58(params, address);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public String deriveFromPublicKey(byte[] publicKey) {
        return SegwitAddress.fromHash(params, Digests.hash160(publicKey)).toString();
    }

    /** 地址 -> scriptPubKey，只支持 P2WPKH 与 P2PKH */
    public byte[] scriptPubKey(String address) {
        try {
            if (address.startsWith("bc1") || address.startsWith("tb1") || address.startsWith("bcrt1")) {
                return BtcTx.p2wpkhScript(SegwitAddress.fromBech32(params, address).getHash());
            }
            byte[] hash = LegacyAddress.fromBase58(params, address).getHash();
            return Bytes.concat(new byte[]{0x76, (byte) 0xa9, 0x14}, hash, new byte[]{(byte) 0x88, (byte) 0xac});
        } catch (AddressFormatException e) {
            throw new CustodyException("ADDRESS_INVALID", "非法 BTC 地址: " + address, e);
        }
    }

    /** scriptPubKey -> 地址，用于从交易反解出参与方 */
    public String addressFromScript(byte[] script) {
        if (BtcTx.isP2wpkh(script)) {
            return SegwitAddress.fromHash(params, Bytes.slice(script, 2, 22)).toString();
        }
        if (BtcTx.isP2pkh(script)) {
            return LegacyAddress.fromPubKeyHash(params, Bytes.slice(script, 3, 23)).toString();
        }
        return null;
    }

    public String txid(byte[] rawTx) {
        return BtcTx.parse(rawTx).txidHex();
    }
}