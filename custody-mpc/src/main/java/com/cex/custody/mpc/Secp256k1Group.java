package com.cex.custody.mpc;

import com.cex.custody.core.CustodyException;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.crypto.ec.CustomNamedCurves;
import org.bouncycastle.math.ec.ECPoint;

import java.math.BigInteger;

/**
 * secp256k1 群运算（BTC / ETH 阈值 ECDSA 使用）。
 * 点编码为 33 字节压缩形式，单位元编码为单字节 0x00。
 */
public final class Secp256k1Group implements Group {

    public static final Secp256k1Group INSTANCE = new Secp256k1Group();
    private static final X9ECParameters CURVE = CustomNamedCurves.getByName("secp256k1");

    private Secp256k1Group() {
    }

    @Override
    public String name() {
        return "secp256k1";
    }

    @Override
    public BigInteger order() {
        return CURVE.getN();
    }

    @Override
    public byte[] generator() {
        return CURVE.getG().normalize().getEncoded(true);
    }

    @Override
    public byte[] identity() {
        return new byte[]{0x00};
    }

    @Override
    public byte[] add(byte[] a, byte[] b) {
        ECPoint sum = decode(a).add(decode(b)).normalize();
        return encode(sum);
    }

    @Override
    public byte[] mul(byte[] point, BigInteger scalar) {
        BigInteger k = scalar(scalar);
        if (k.signum() == 0) {
            return identity();
        }
        return encode(decode(point).multiply(k).normalize());
    }

    @Override
    public byte[] mulG(BigInteger scalar) {
        BigInteger k = scalar(scalar);
        if (k.signum() == 0) {
            return identity();
        }
        return encode(CURVE.getG().multiply(k).normalize());
    }

    @Override
    public boolean isIdentity(byte[] point) {
        return point.length == 1 && point[0] == 0x00;
    }

    @Override
    public BigInteger xCoordinate(byte[] point) {
        return decode(point).normalize().getAffineXCoord().toBigInteger();
    }

    private static ECPoint decode(byte[] encoded) {
        if (encoded.length == 1 && encoded[0] == 0x00) {
            return CURVE.getCurve().getInfinity();
        }
        try {
            return CURVE.getCurve().decodePoint(encoded);
        } catch (RuntimeException e) {
            throw new CustodyException("POINT_INVALID", "非法 secp256k1 点", e);
        }
    }

    private static byte[] encode(ECPoint point) {
        if (point.isInfinity()) {
            return new byte[]{0x00};
        }
        return point.getEncoded(true);
    }
}