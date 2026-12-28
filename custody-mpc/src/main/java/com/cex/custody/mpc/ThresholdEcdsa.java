package com.cex.custody.mpc;

import com.cex.custody.core.CustodyException;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阈值 ECDSA（secp256k1）。结构对齐 GG18 的两轮 MtA，但省略了恶意安全所需的
 * 范围证明与 δ 掩码求逆，属于**演示级 honest-but-curious 实现**。
 *
 * 记号：k = Σk_i，γ = Σγ_i，δ = k·γ，x = Σλ_i·x_i
 *   1. R = Γ·δ⁻¹（Γ = γG），即 R = (1/k)G，r = R.x
 *   2. μ = k·x，通过 MtA 得到 μ 的加法分片（k 与 γ 分别承担不同的掩码职责：
 *      γ 只用于隐藏 R 对应的 nonce，μ 仍按真实 nonce 计算）
 *   3. s = m·k + r·μ = k(m + r·x)，恰好是 nonce 为 1/k 的合法 ECDSA 签名
 */
public final class ThresholdEcdsa {

    public record Signature(BigInteger r, BigInteger s, byte[] rPoint) {
        /** 64 字节 r||s，可直接用于 BTC / EVM 交易 */
        public byte[] toBytes() {
            byte[] out = new byte[64];
            System.arraycopy(to32(r), 0, out, 0, 32);
            System.arraycopy(to32(s), 0, out, 32, 32);
            return out;
        }

        private static byte[] to32(BigInteger value) {
            byte[] raw = value.toByteArray();
            byte[] out = new byte[32];
            if (raw.length > 32) {
                System.arraycopy(raw, raw.length - 32, out, 0, 32);
            } else {
                System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
            }
            return out;
        }
    }

    private static final int MAX_ATTEMPTS = 8;

    private ThresholdEcdsa() {
    }

    public static Signature sign(List<KeyShare> subset, byte[] messageHash, SecureRandom random) {
        if (subset.isEmpty()) {
            throw new CustodyException("MPC_CONFIG_INVALID", "签名参与方集合为空");
        }
        KeyShare sample = subset.get(0);
        if (!"secp256k1".equals(sample.curve())) {
            throw new CustodyException("MPC_CURVE_MISMATCH", "阈值 ECDSA 只支持 secp256k1");
        }
        if (subset.size() != sample.threshold()) {
            throw new CustodyException("MPC_CONFIG_INVALID",
                    "参与方数量 " + subset.size() + " 与阈值 " + sample.threshold() + " 不一致");
        }
        Group group = Secp256k1Group.INSTANCE;
        BigInteger q = group.order();
        BigInteger m = new BigInteger(1, messageHash).mod(q);

        List<Integer> ids = new ArrayList<>(subset.size());
        for (KeyShare share : subset) {
            ids.add(share.participantId());
        }
        // 每个参与方的 Paillier 密钥（真实部署中各自独立持有）
        Map<Integer, Paillier.PrivateKey> paillierKeys = new LinkedHashMap<>();
        for (Integer id : ids) {
            paillierKeys.put(id, Paillier.generate(1024, random));
        }

        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Map<Integer, BigInteger> nonceShares = new LinkedHashMap<>();
            Map<Integer, BigInteger> gammaShares = new LinkedHashMap<>();
            Map<Integer, byte[]> gammaPoints = new LinkedHashMap<>();
            for (Integer id : ids) {
                nonceShares.put(id, randomScalar(q, random));
                BigInteger gamma = randomScalar(q, random);
                gammaShares.put(id, gamma);
                gammaPoints.put(id, group.mulG(gamma));
            }

            byte[] gamma = group.identity();
            for (Integer id : ids) {
                gamma = group.add(gamma, gammaPoints.get(id));
            }

            // δ 的加法分片
            Map<Integer, BigInteger> deltaShares = new LinkedHashMap<>();
            for (Integer id : ids) {
                deltaShares.put(id, nonceShares.get(id).multiply(gammaShares.get(id)).mod(q));
            }
            for (Integer i : ids) {
                for (Integer j : ids) {
                    if (i.equals(j)) {
                        continue;
                    }
                    Mta.Result result = Mta.run(nonceShares.get(i), gammaShares.get(j),
                            paillierKeys.get(j), q, random);
                    deltaShares.put(i, deltaShares.get(i).add(result.alpha()).mod(q));
                    deltaShares.put(j, deltaShares.get(j).add(result.beta()).mod(q));
                }
            }
            BigInteger delta = BigInteger.ZERO;
            for (Integer id : ids) {
                delta = delta.add(deltaShares.get(id)).mod(q);
            }
            if (delta.signum() == 0) {
                continue;
            }
            BigInteger deltaInv = delta.modInverse(q);

            byte[] rPoint = group.mul(gamma, deltaInv);
            if (group.isIdentity(rPoint)) {
                continue;
            }
            BigInteger r = group.xCoordinate(rPoint).mod(q);
            if (r.signum() == 0) {
                continue;
            }

            // μ = k·x 的加法分片，x 先转成加法分片 w_j = λ_j·x_j
            Map<Integer, BigInteger> additiveX = new LinkedHashMap<>();
            for (Integer id : ids) {
                BigInteger lambda = FeldmanVss.lagrangeCoefficient(q, ids, id);
                additiveX.put(id, secretOf(subset, id).multiply(lambda).mod(q));
            }
            Map<Integer, BigInteger> muShares = new LinkedHashMap<>();
            for (Integer id : ids) {
                muShares.put(id, nonceShares.get(id).multiply(additiveX.get(id)).mod(q));
            }
            for (Integer i : ids) {
                for (Integer j : ids) {
                    if (i.equals(j)) {
                        continue;
                    }
                    Mta.Result result = Mta.run(nonceShares.get(i), additiveX.get(j),
                            paillierKeys.get(j), q, random);
                    muShares.put(i, muShares.get(i).add(result.alpha()).mod(q));
                    muShares.put(j, muShares.get(j).add(result.beta()).mod(q));
                }
            }

            BigInteger s = BigInteger.ZERO;
            for (Integer id : ids) {
                BigInteger partial = m.multiply(nonceShares.get(id))
                        .add(r.multiply(muShares.get(id)))
                        .mod(q);
                s = s.add(partial).mod(q);
            }
            if (s.signum() == 0) {
                continue;
            }
            // low-S 规范化：BTC/ETH 都要求 s <= n/2
            if (s.compareTo(q.shiftRight(1)) > 0) {
                s = q.subtract(s);
            }
            return new Signature(r, s, rPoint);
        }
        throw new CustodyException("MPC_SIGN_FAILED", "阈值签名在 " + MAX_ATTEMPTS + " 次尝试内未产出合法签名");
    }

    private static BigInteger secretOf(List<KeyShare> subset, int id) {
        for (KeyShare share : subset) {
            if (share.participantId() == id) {
                return share.secretShare();
            }
        }
        throw new CustodyException("MPC_CONFIG_INVALID", "缺少参与方分片: " + id);
    }

    private static BigInteger randomScalar(BigInteger q, SecureRandom random) {
        BigInteger value;
        do {
            value = new BigInteger(q.bitLength() + 64, random).mod(q);
        } while (value.signum() == 0);
        return value;
    }
}