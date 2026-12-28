package com.cex.custody.chains;

import com.cex.custody.core.CustodyException;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.ec.CustomNamedCurves;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import org.bouncycastle.crypto.params.ECPublicKeyParameters;
import org.bouncycastle.crypto.signers.ECDSASigner;
import org.bouncycastle.crypto.signers.HMacDSAKCalculator;
import org.bouncycastle.math.ec.ECAlgorithms;
import org.bouncycastle.math.ec.ECPoint;

import java.math.BigInteger;
import java.util.Arrays;

/**
 * secp256k1 签名原语（BTC / EVM 共用）。
 * 签名固定为 64 字节 r||s，强制 low-S，符合 BIP-62 与 EIP-2。
 */
public final class Secp256k1 {

    public static final X9ECParameters CURVE = CustomNamedCurves.getByName("secp256k1");
    public static final ECDomainParameters DOMAIN =
            new ECDomainParameters(CURVE.getCurve(), CURVE.getG(), CURVE.getN(), CURVE.getH());
    public static final BigInteger N = CURVE.getN();
    private static final BigInteger HALF_N = N.shiftRight(1);

    private Secp256k1() {
    }

    public static byte[] publicKey(byte[] privateKey, boolean compressed) {
        BigInteger d = new BigInteger(1, privateKey);
        requireScalar(d);
        return CURVE.getG().multiply(d).normalize().getEncoded(compressed);
    }

    /** RFC6979 确定性签名，返回 64 字节 r||s（low-S） */
    public static byte[] sign(byte[] privateKey, byte[] hash32) {
        BigInteger d = new BigInteger(1, privateKey);
        requireScalar(d);
        ECDSASigner signer = new ECDSASigner(new HMacDSAKCalculator(new SHA256Digest()));
        signer.init(true, new ECPrivateKeyParameters(d, DOMAIN));
        BigInteger[] rs = signer.generateSignature(hash32);
        BigInteger s = rs[1].compareTo(HALF_N) > 0 ? N.subtract(rs[1]) : rs[1];
        return Bytes.concat(Bytes.to32(rs[0]), Bytes.to32(s));
    }

    public static boolean verify(byte[] publicKey, byte[] hash32, byte[] signature64) {
        if (signature64.length != 64) {
            return false;
        }
        BigInteger r = new BigInteger(1, Arrays.copyOfRange(signature64, 0, 32));
        BigInteger s = new BigInteger(1, Arrays.copyOfRange(signature64, 32, 64));
        if (r.signum() == 0 || s.signum() == 0 || r.compareTo(N) >= 0 || s.compareTo(N) >= 0) {
            return false;
        }
        ECPoint point;
        try {
            point = CURVE.getCurve().decodePoint(publicKey);
        } catch (RuntimeException e) {
            return false;
        }
        ECDSASigner verifier = new ECDSASigner();
        verifier.init(false, new ECPublicKeyParameters(point, DOMAIN));
        return verifier.verifySignature(hash32, r, s);
    }

    /**
     * 由 (r,s,recId) 恢复签名公钥，用于 EVM 交易验签与 from 地址推导。
     *
     * @param recId 0/1（y 奇偶），EIP-1559 中即 yParity
     */
    public static byte[] recoverPublicKey(byte[] hash32, byte[] signature64, int recId) {
        if (recId < 0 || recId > 3) {
            throw new CustodyException("SIGN_INVALID", "非法恢复标识: " + recId);
        }
        BigInteger r = new BigInteger(1, Arrays.copyOfRange(signature64, 0, 32));
        BigInteger s = new BigInteger(1, Arrays.copyOfRange(signature64, 32, 64));
        BigInteger prime = CURVE.getCurve().getField().getCharacteristic();
        BigInteger x = r.add(N.multiply(BigInteger.valueOf(recId / 2)));
        if (x.compareTo(prime) >= 0) {
            throw new CustodyException("SIGN_INVALID", "恢复点 x 超出域");
        }
        byte[] compressed = Bytes.concat(
                new byte[]{(byte) ((recId & 1) == 1 ? 0x03 : 0x02)},
                Bytes.to32(x));
        ECPoint rPoint;
        try {
            rPoint = CURVE.getCurve().decodePoint(compressed).normalize();
        } catch (RuntimeException e) {
            throw new CustodyException("SIGN_INVALID", "恢复点不在曲线上", e);
        }
        BigInteger e = new BigInteger(1, hash32).mod(N);
        BigInteger rInv = r.modInverse(N);
        BigInteger u1 = e.negate().mod(N).multiply(rInv).mod(N);
        BigInteger u2 = s.multiply(rInv).mod(N);
        ECPoint q = ECAlgorithms.sumOfTwoMultiplies(CURVE.getG(), u1, rPoint, u2).normalize();
        if (q.isInfinity()) {
            throw new CustodyException("SIGN_INVALID", "恢复得到无穷远点");
        }
        return q.getEncoded(true);
    }

    /** 计算签名的 yParity：逐个尝试恢复标识，与签名者公钥比对 */
    public static int yParity(byte[] hash32, byte[] signature64, byte[] signerPublicKey) {
        for (int recId = 0; recId < 2; recId++) {
            try {
                if (Arrays.equals(recoverPublicKey(hash32, signature64, recId), signerPublicKey)) {
                    return recId;
                }
            } catch (CustodyException ignored) {
                // 该恢复标识无效，继续尝试
            }
        }
        throw new CustodyException("SIGN_INVALID", "无法确定签名的 yParity，签名与公钥不匹配");
    }

    public static BigInteger toScalar(byte[] value) {
        return new BigInteger(1, value);
    }

    private static void requireScalar(BigInteger d) {
        if (d.signum() <= 0 || d.compareTo(N) >= 0) {
            throw new CustodyException("KEY_INVALID", "secp256k1 私钥超出取值范围");
        }
    }
}