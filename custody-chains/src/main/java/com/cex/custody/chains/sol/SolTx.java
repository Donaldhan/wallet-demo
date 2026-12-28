package com.cex.custody.chains.sol;

import com.cex.custody.chains.Bytes;
import com.cex.custody.core.CustodyException;

import java.util.ArrayList;
import java.util.List;

/**
 * Solana 交易外壳：shortvec(签名数) + 签名 + v0 消息。
 * 签名直接覆盖消息字节（含 0x80 版本前缀），不做二次哈希。
 */
public record SolTx(List<byte[]> signatures, SolMessage message) {

    public SolTx {
        signatures = List.copyOf(signatures);
    }

    public byte[] serialize() {
        byte[] messageBytes = message.serialize();
        byte[] out = new byte[0];
        out = Bytes.concat(out, Bytes.shortVec(signatures.size()));
        for (byte[] signature : signatures) {
            if (signature.length != 64) {
                throw new CustodyException("SIGN_INVALID", "Ed25519 签名必须为 64 字节");
            }
            out = Bytes.concat(out, signature);
        }
        return Bytes.concat(out, messageBytes);
    }

    public static SolTx parse(byte[] raw) {
        Bytes.Reader reader = new Bytes.Reader(raw);
        int signatureCount = reader.shortVec();
        List<byte[]> signatures = new ArrayList<>(signatureCount);
        for (int i = 0; i < signatureCount; i++) {
            signatures.add(reader.take(64));
        }
        byte[] messageBytes = reader.take(raw.length - reader.position());
        return new SolTx(signatures, SolMessage.parse(messageBytes));
    }

    /** 交易签名（base58 的第一个签名），Solana 用首个签名作为交易标识 */
    public String signatureBase58() {
        return signatures.isEmpty() ? null : com.cex.custody.chains.Base58.encode(signatures.get(0));
    }
}