package com.cex.custody.mpc;

import com.cex.custody.core.CustodyException;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feldman 可验证秘密共享（VSS）。
 *
 * 分发方对多项式 f(x) = a0 + a1·x + ... + a(t-1)·x^(t-1) 公开系数承诺 A_k = a_k·G，
 * 参与方 j 收到 f(j) 后可用 Σ j^k·A_k == f(j)·G 自行验证，无需信任分发方。
 *
 * 分片刷新时使用 a0 = 0 的多项式，保证公钥不变。
 */
public final class FeldmanVss {

    public record Deal(int dealerId, List<BigInteger> coefficients, List<byte[]> commitments,
                       Map<Integer, BigInteger> shares) {
    }

    private FeldmanVss() {
    }

    public static Deal deal(Group group, int dealerId, int threshold, int participants,
                            boolean zeroConstant, SecureRandom random) {
        BigInteger q = group.order();
        List<BigInteger> coefficients = new ArrayList<>(threshold);
        for (int k = 0; k < threshold; k++) {
            if (k == 0 && zeroConstant) {
                coefficients.add(BigInteger.ZERO);
            } else {
                coefficients.add(randomNonZero(q, random));
            }
        }
        List<byte[]> commitments = new ArrayList<>(threshold);
        for (BigInteger coefficient : coefficients) {
            commitments.add(coefficient.signum() == 0 ? group.identity() : group.mulG(coefficient));
        }
        Map<Integer, BigInteger> shares = new LinkedHashMap<>();
        for (int j = 1; j <= participants; j++) {
            shares.put(j, evaluate(coefficients, j, q));
        }
        return new Deal(dealerId, coefficients, commitments, shares);
    }

    /** Horner 法求 f(x) mod q */
    public static BigInteger evaluate(List<BigInteger> coefficients, int x, BigInteger q) {
        BigInteger result = BigInteger.ZERO;
        BigInteger xValue = BigInteger.valueOf(x);
        for (int k = coefficients.size() - 1; k >= 0; k--) {
            result = result.multiply(xValue).add(coefficients.get(k)).mod(q);
        }
        return result;
    }

    /** 用公开承诺校验分片：f(j)·G == Σ j^k·C_k */
    public static boolean verify(Group group, List<byte[]> commitments, int participantId, BigInteger share) {
        byte[] expected = commitmentAt(group, commitments, participantId);
        byte[] actual = group.mulG(share);
        return java.util.Arrays.equals(expected, actual);
    }

    /** 计算 Σ j^k·C_k，即该参与方应得的公钥分片 */
    public static byte[] commitmentAt(Group group, List<byte[]> commitments, int participantId) {
        BigInteger q = group.order();
        BigInteger base = BigInteger.valueOf(participantId).mod(q);
        BigInteger power = BigInteger.ONE;
        byte[] acc = group.identity();
        for (byte[] commitment : commitments) {
            if (!group.isIdentity(commitment)) {
                acc = group.add(acc, group.mul(commitment, power));
            }
            power = power.multiply(base).mod(q);
        }
        return acc;
    }

    /** Lagrange 系数 λ_i，使 Σ_{i∈S} λ_i·f(i) = f(0) */
    public static BigInteger lagrangeCoefficient(BigInteger q, List<Integer> participants, int self) {
        BigInteger numerator = BigInteger.ONE;
        BigInteger denominator = BigInteger.ONE;
        BigInteger selfValue = BigInteger.valueOf(self);
        for (Integer other : participants) {
            if (other == self) {
                continue;
            }
            BigInteger otherValue = BigInteger.valueOf(other);
            numerator = numerator.multiply(otherValue.negate()).mod(q);
            denominator = denominator.multiply(selfValue.subtract(otherValue)).mod(q);
        }
        if (denominator.signum() == 0) {
            throw new CustodyException("MPC_INVALID", "Lagrange 分母为 0，参与方集合存在重复");
        }
        return numerator.multiply(denominator.modInverse(q)).mod(q);
    }

    private static BigInteger randomNonZero(BigInteger q, SecureRandom random) {
        BigInteger value;
        do {
            value = new BigInteger(q.bitLength() + 64, random).mod(q);
        } while (value.signum() == 0);
        return value;
    }
}