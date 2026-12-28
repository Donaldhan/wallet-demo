package com.cex.custody.mpc;

import java.math.BigInteger;
import java.security.SecureRandom;

/**
 * Paillier 加法同态加密。MtA（乘法转加法）协议的核心组件：
 * 只有密文可乘（对应明文相加）这一性质，才能让两方在不暴露各自因子的前提下拆分乘积。
 *
 * 参数：g = n + 1，lambda = lcm(p-1, q-1)，mu = lambda^-1 mod n。
 */
public final class Paillier {

    public record PublicKey(BigInteger n, BigInteger nSquare) {
        public BigInteger g() {
            return n.add(BigInteger.ONE);
        }
    }

    public record PrivateKey(PublicKey publicKey, BigInteger lambda, BigInteger mu) {
    }

    private Paillier() {
    }

    public static PrivateKey generate(int bits, SecureRandom random) {
        int primeBits = bits / 2;
        BigInteger p = BigInteger.probablePrime(primeBits, random);
        BigInteger q;
        do {
            q = BigInteger.probablePrime(primeBits, random);
        } while (p.equals(q));
        BigInteger n = p.multiply(q);
        BigInteger lambda = lcm(p.subtract(BigInteger.ONE), q.subtract(BigInteger.ONE));
        BigInteger mu = lambda.modInverse(n);
        return new PrivateKey(new PublicKey(n, n.multiply(n)), lambda, mu);
    }

    /** 加密 m ∈ [0, n) */
    public static BigInteger encrypt(PublicKey key, BigInteger message, SecureRandom random) {
        BigInteger m = message.mod(key.n());
        BigInteger r;
        do {
            r = new BigInteger(key.n().bitLength(), random).mod(key.n());
        } while (r.signum() == 0 || !r.gcd(key.n()).equals(BigInteger.ONE));
        BigInteger gm = key.g().modPow(m, key.nSquare());
        BigInteger rn = r.modPow(key.n(), key.nSquare());
        return gm.multiply(rn).mod(key.nSquare());
    }

    public static BigInteger decrypt(PrivateKey key, BigInteger ciphertext) {
        BigInteger n = key.publicKey().n();
        BigInteger u = ciphertext.modPow(key.lambda(), key.publicKey().nSquare());
        BigInteger l = u.subtract(BigInteger.ONE).divide(n);
        return l.multiply(key.mu()).mod(n);
    }

    /** 密文相乘 = 明文相加 */
    public static BigInteger add(PublicKey key, BigInteger c1, BigInteger c2) {
        return c1.multiply(c2).mod(key.nSquare());
    }

    /** 密文取幂 = 明文乘以常数 */
    public static BigInteger multiply(PublicKey key, BigInteger ciphertext, BigInteger scalar) {
        return ciphertext.modPow(scalar.mod(key.n()), key.nSquare());
    }

    private static BigInteger lcm(BigInteger a, BigInteger b) {
        return a.divide(a.gcd(b)).multiply(b);
    }
}