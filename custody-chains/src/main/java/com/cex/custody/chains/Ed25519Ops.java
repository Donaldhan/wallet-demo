package com.cex.custody.chains;

import com.cex.custody.core.CustodyException;
import org.bouncycastle.math.ec.rfc8032.Ed25519;

import java.math.BigInteger;

/**
 * Ed25519 原语（SOL）。
 * 签名/验签直接使用 Bouncy Castle 的 RFC 8032 实现；
 * 曲线判断用于 Solana PDA 派生（地址必须不在曲线上）。
 */
public final class Ed25519Ops {

    /** 曲线常量：p = 2^255 - 19，d = -121665/121666 mod p */
    public static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    public static final BigInteger D = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
    private static final BigInteger SQRT_EXP = P.subtract(BigInteger.ONE).shiftRight(1);

    private Ed25519Ops() {
    }

    public static byte[] sign(byte[] privateSeed32, byte[] publicKey32, byte[] message) {
        if (privateSeed32.length != 32 || publicKey32.length != 32) {
            throw new CustodyException("KEY_INVALID", "Ed25519 私钥/公钥必须为 32 字节");
        }
        byte[] signature = new byte[64];
        Ed25519.sign(privateSeed32, 0, publicKey32, 0, message, 0, message.length, signature, 0);
        return signature;
    }

    public static boolean verify(byte[] publicKey32, byte[] message, byte[] signature64) {
        if (publicKey32.length != 32 || signature64.length != 64) {
            return false;
        }
        try {
            return Ed25519.verify(signature64, 0, publicKey32, 0, message, 0, message.length);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 判断 32 字节压缩点是否落在 ed25519 曲线上。
     * 解法：由 y 反解 x²，再用欧拉准则判断二次剩余。
     */
    public static boolean isOnCurve(byte[] compressed32) {
        BigInteger p = P;
        byte[] le = Bytes.reverse(compressed32.clone());
        BigInteger y = new BigInteger(1, le).mod(BigInteger.ONE.shiftLeft(255));
        BigInteger y2 = y.multiply(y).mod(p);
        BigInteger u = y2.subtract(BigInteger.ONE).mod(p);
        BigInteger v = D.multiply(y2).add(BigInteger.ONE).mod(p);
        BigInteger x2 = u.multiply(v.modInverse(p)).mod(p);
        if (x2.signum() == 0) {
            return true;
        }
        return x2.modPow(SQRT_EXP, p).equals(BigInteger.ONE);
    }

    public static byte[] compress(BigInteger x, BigInteger y) {
        byte[] out = Bytes.reverse(Bytes.to32(y));
        // 最高位存放 x 的奇偶
        if (x.testBit(0)) {
            out[0] |= (byte) 0x80;
        }
        return out;
    }
}