package com.cex.custody.chains;

import com.cex.custody.core.CustodyException;
import org.bouncycastle.crypto.digests.KeccakDigest;
import org.bouncycastle.crypto.digests.RIPEMD160Digest;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.macs.HMac;
import org.bouncycastle.crypto.params.KeyParameter;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 链上摘要集合。不同链的哈希语义不可混用：
 * BTC 用 sha256d / hash160，EVM 用 keccak256，SOL 用 sha256（PDA）与 ed25519 内部 sha512。
 */
public final class Digests {

    private Digests() {
    }

    public static byte[] sha256(byte[] data) {
        return digest(new SHA256Digest(), data);
    }

    /** Bitcoin 双 SHA-256 */
    public static byte[] sha256d(byte[] data) {
        return sha256(sha256(data));
    }

    public static byte[] ripemd160(byte[] data) {
        return digest(new RIPEMD160Digest(), data);
    }

    /** Bitcoin P2PKH/P2WPKH 公钥哈希 */
    public static byte[] hash160(byte[] data) {
        return ripemd160(sha256(data));
    }

    /** Ethereum keccak256（注意：不是 NIST SHA3-256） */
    public static byte[] keccak256(byte[] data) {
        return digest(new KeccakDigest(256), data);
    }

    public static byte[] sha512(byte[] data) {
        return digest(new SHA512Digest(), data);
    }

    public static byte[] hmacSha512(byte[] key, byte[] data) {
        HMac mac = new HMac(new SHA512Digest());
        mac.init(new KeyParameter(key));
        mac.update(data, 0, data.length);
        byte[] out = new byte[64];
        mac.doFinal(out, 0);
        return out;
    }

    public static byte[] sha3_256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA3-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new CustodyException("CRYPTO_UNAVAILABLE", "JVM 缺少 SHA3-256", e);
        }
    }

    private static byte[] digest(org.bouncycastle.crypto.Digest digest, byte[] data) {
        digest.update(data, 0, data.length);
        byte[] out = new byte[digest.getDigestSize()];
        digest.doFinal(out, 0);
        return out;
    }
}