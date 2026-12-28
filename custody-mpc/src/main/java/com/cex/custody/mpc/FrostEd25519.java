package com.cex.custody.mpc;

import com.cex.custody.core.CustodyException;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * FROST 风格阈值 Ed25519（SOL 使用）。
 *
 * 两轮协议：
 *   1. 每个参与方广播 (D_i, E_i) = (d_i·G, e_i·G)，binding factor ρ_i = H(i, m, B)
 *      R = Σ(D_i + ρ_i·E_i)
 *   2. 挑战 c = H(R, X, m)，z_i = d_i + ρ_i·e_i + λ_i·c·x_i，S = Σ z_i
 *
 * 最终 (R, S) 是**标准 Ed25519 签名**，可直接被任意 ed25519 验签器接受。
 */
public final class FrostEd25519 {

    public record Signature(byte[] rPoint, byte[] s, byte[] bytes) {
    }

    private FrostEd25519() {
    }

    public static Signature sign(List<KeyShare> subset, byte[] message, SecureRandom random) {
        if (subset.isEmpty()) {
            throw new CustodyException("MPC_CONFIG_INVALID", "签名参与方集合为空");
        }
        KeyShare sample = subset.get(0);
        if (!"ed25519".equals(sample.curve())) {
            throw new CustodyException("MPC_CURVE_MISMATCH", "阈值 Ed25519 只支持 ed25519 曲线");
        }
        if (subset.size() != sample.threshold()) {
            throw new CustodyException("MPC_CONFIG_INVALID",
                    "参与方数量 " + subset.size() + " 与阈值 " + sample.threshold() + " 不一致");
        }
        Group group = Ed25519Group.INSTANCE;
        BigInteger l = group.order();
        List<Integer> ids = new ArrayList<>(subset.size());
        for (KeyShare share : subset) {
            ids.add(share.participantId());
        }
        ids.sort(Integer::compareTo);

        // 第一轮：承诺
        Map<Integer, BigInteger> dShares = new LinkedHashMap<>();
        Map<Integer, BigInteger> eShares = new LinkedHashMap<>();
        Map<Integer, byte[]> dPoints = new LinkedHashMap<>();
        Map<Integer, byte[]> ePoints = new LinkedHashMap<>();
        for (Integer id : ids) {
            BigInteger d = randomScalar(l, random);
            BigInteger e = randomScalar(l, random);
            dShares.put(id, d);
            eShares.put(id, e);
            dPoints.put(id, group.mulG(d));
            ePoints.put(id, group.mulG(e));
        }
        byte[] bindingSeed = bindingSeed(ids, dPoints, ePoints);

        // 计算 R 与 binding factor
        byte[] rPoint = group.identity();
        Map<Integer, BigInteger> rhos = new LinkedHashMap<>();
        for (Integer id : ids) {
            BigInteger rho = hashToScalar(l, new byte[]{id.byteValue()}, message, bindingSeed);
            rhos.put(id, rho);
            byte[] contribution = group.add(dPoints.get(id), group.mul(ePoints.get(id), rho));
            rPoint = group.add(rPoint, contribution);
        }
        if (group.isIdentity(rPoint)) {
            throw new CustodyException("MPC_SIGN_FAILED", "聚合 nonce 点为单位元");
        }

        byte[] publicKey;
        byte[] challengeInput;
        BigInteger challenge;
        {
            publicKey = sample.publicKey();
            challenge = hashToScalar(l, rPoint, publicKey, message);
        }

        // 第二轮：响应
        BigInteger s = BigInteger.ZERO;
        for (Integer id : ids) {
            BigInteger lambda = FeldmanVss.lagrangeCoefficient(l, ids, id);
            BigInteger z = dShares.get(id)
                    .add(rhos.get(id).multiply(eShares.get(id)))
                    .add(lambda.multiply(challenge).multiply(secretOf(subset, id)))
                    .mod(l);
            s = s.add(z).mod(l);
        }

        byte[] sLe = toLe32(s);
        byte[] signature = new byte[64];
        System.arraycopy(rPoint, 0, signature, 0, 32);
        System.arraycopy(sLe, 0, signature, 32, 32);
        return new Signature(rPoint, sLe, signature);
    }

    /** 用群方程自校验：S·G == R + c·X */
    public static boolean verify(byte[] publicKey, byte[] message, byte[] signature) {
        if (signature.length != 64 || publicKey.length != 32) {
            return false;
        }
        Group group = Ed25519Group.INSTANCE;
        byte[] rPoint = new byte[32];
        System.arraycopy(signature, 0, rPoint, 0, 32);
        BigInteger s = fromLe(signature, 32);
        BigInteger c = hashToScalar(group.order(), rPoint, publicKey, message);
        byte[] left = group.mulG(s);
        byte[] right = group.add(rPoint, group.mul(publicKey, c));
        return java.util.Arrays.equals(left, right);
    }

    private static byte[] bindingSeed(List<Integer> ids, Map<Integer, byte[]> dPoints,
                                      Map<Integer, byte[]> ePoints) {
        MessageDigest digest = sha512();
        for (Integer id : ids) {
            digest.update(id.byteValue());
            digest.update(dPoints.get(id));
            digest.update(ePoints.get(id));
        }
        return digest.digest();
    }

    private static BigInteger hashToScalar(BigInteger order, byte[]... parts) {
        MessageDigest digest = sha512();
        for (byte[] part : parts) {
            digest.update(part);
        }
        byte[] hashed = digest.digest();
        // RFC 8032 把 SHA-512 输出按小端解释为整数再对 L 取模
        byte[] be = new byte[hashed.length];
        for (int i = 0; i < hashed.length; i++) {
            be[i] = hashed[hashed.length - 1 - i];
        }
        return new BigInteger(1, be).mod(order);
    }

    private static MessageDigest sha512() {
        try {
            return MessageDigest.getInstance("SHA-512");
        } catch (NoSuchAlgorithmException e) {
            throw new CustodyException("CRYPTO_UNAVAILABLE", "JVM 缺少 SHA-512", e);
        }
    }

    private static BigInteger secretOf(List<KeyShare> subset, int id) {
        for (KeyShare share : subset) {
            if (share.participantId() == id) {
                return share.secretShare();
            }
        }
        throw new CustodyException("MPC_CONFIG_INVALID", "缺少参与方分片: " + id);
    }

    private static BigInteger randomScalar(BigInteger order, SecureRandom random) {
        BigInteger value;
        do {
            value = new BigInteger(order.bitLength() + 64, random).mod(order);
        } while (value.signum() == 0);
        return value;
    }

    private static byte[] toLe32(BigInteger value) {
        byte[] be = value.toByteArray();
        byte[] out = new byte[32];
        for (int i = 0; i < 32 && i < be.length; i++) {
            out[i] = be[be.length - 1 - i];
        }
        return out;
    }

    private static BigInteger fromLe(byte[] source, int offset) {
        byte[] be = new byte[32];
        for (int i = 0; i < 32; i++) {
            be[i] = source[offset + 31 - i];
        }
        return new BigInteger(1, be);
    }
}