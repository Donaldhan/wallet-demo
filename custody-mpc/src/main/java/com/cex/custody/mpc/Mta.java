package com.cex.custody.mpc;

import java.math.BigInteger;
import java.security.SecureRandom;

/**
 * MtA（Multiplicative-to-Additive）协议：两方各持 a、b，输出加法分片 (α, β)
 * 满足 α + β = a·b，任何一方单独都无法得知对方输入。
 *
 * 流程（接收方 j 持有 Paillier 私钥）：
 *   1. i: c = Enc_pk_j(a)
 *   2. j: 取随机 β，回传 c^b · Enc(-β)
 *   3. i: 解密得到 α = a·b - β
 *
 * 演示说明：两方在同一进程内顺序执行，协议消息与数学关系与线上实现一致；
 * 生产环境需叠加范围证明（Range Proof）以抵抗恶意输入。
 */
public final class Mta {

    public record Result(BigInteger alpha, BigInteger beta) {
        /** 校验关系必须成立：α + β = a·b */
        public boolean consistent(BigInteger a, BigInteger b) {
            return alpha.add(beta).equals(a.multiply(b));
        }
    }

    private Mta() {
    }

    public static Result run(BigInteger a, BigInteger b, Paillier.PrivateKey receiverKey,
                             BigInteger order, SecureRandom random) {
        Paillier.PublicKey publicKey = receiverKey.publicKey();
        BigInteger n = publicKey.n();

        // 1. 发送方加密自己的乘数
        BigInteger ciphertext = Paillier.encrypt(publicKey, a, random);

        // 2. 接收方乘以自己的乘数，并用随机掩码 β 抵消
        BigInteger beta;
        do {
            beta = new BigInteger(order.bitLength() + 64, random).mod(order);
        } while (beta.signum() == 0);

        BigInteger masked = Paillier.add(publicKey,
                Paillier.multiply(publicKey, ciphertext, b),
                Paillier.encrypt(publicKey, n.subtract(beta), random));

        // 3. 发送方解密，得到可能为负的 α
        BigInteger decrypted = Paillier.decrypt(receiverKey, masked);
        BigInteger alpha = decrypted.compareTo(n.shiftRight(1)) > 0 ? decrypted.subtract(n) : decrypted;

        Result result = new Result(alpha, beta);
        if (!result.consistent(a, b)) {
            throw new com.cex.custody.core.CustodyException("MPC_MTA_INVALID",
                    "MtA 输出不满足 α+β=a·b（a=" + a + ", b=" + b + "）");
        }
        return result;
    }
}