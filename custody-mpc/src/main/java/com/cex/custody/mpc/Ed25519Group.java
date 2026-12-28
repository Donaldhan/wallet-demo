package com.cex.custody.mpc;

import com.cex.custody.core.CustodyException;

import java.math.BigInteger;

/**
 * ed25519 群运算（SOL 阈值 Ed25519 使用）。
 *
 * 采用扭曲爱德华兹曲线仿射坐标：
 *   x² + y² = 1 + d·x²·y²,  a = -1,  p = 2^255 - 19
 * 加法公式：
 *   x3 = (x1·y2 + x2·y1) / (1 + d·x1·x2·y1·y2)
 *   y3 = (y1·y2 + x1·x2) / (1 - d·x1·x2·y1·y2)
 *
 * 使用 BigInteger 仿射运算换取可读性；生产环境应改为扩展坐标 + 常数时间实现。
 */
public final class Ed25519Group implements Group {

    public static final Ed25519Group INSTANCE = new Ed25519Group();
    /** 群的阶 L = 2^252 + 27742317777372353535851937790883648493 */
    public static final BigInteger L = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger D = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
    private static final BigInteger TWO = BigInteger.valueOf(2);
    private static final BigInteger SQRT_M1 = TWO.modPow(P.subtract(BigInteger.ONE).shiftRight(2), P);

    /** 标准基点 B：y = 4/5，x 取偶数 */
    private static final BigInteger BY = BigInteger.valueOf(4)
            .multiply(BigInteger.valueOf(5).modInverse(P)).mod(P);
    private static final BigInteger BX = recoverX(BY, false);
    private static final Point BASE = new Point(BX, BY);
    private static final Point IDENTITY_POINT = new Point(BigInteger.ZERO, BigInteger.ONE);

    private Ed25519Group() {
    }

    private record Point(BigInteger x, BigInteger y) {
    }

    @Override
    public String name() {
        return "ed25519";
    }

    @Override
    public BigInteger order() {
        return L;
    }

    @Override
    public byte[] generator() {
        return encode(BASE);
    }

    @Override
    public byte[] identity() {
        return encode(IDENTITY_POINT);
    }

    @Override
    public byte[] add(byte[] a, byte[] b) {
        return encode(addPoints(decode(a), decode(b)));
    }

    @Override
    public byte[] mul(byte[] point, BigInteger scalar) {
        BigInteger k = scalar(scalar);
        if (k.signum() == 0) {
            return identity();
        }
        return encode(multiply(decode(point), k));
    }

    @Override
    public byte[] mulG(BigInteger scalar) {
        BigInteger k = scalar(scalar);
        if (k.signum() == 0) {
            return identity();
        }
        return encode(multiply(BASE, k));
    }

    @Override
    public boolean isIdentity(byte[] point) {
        Point p = decode(point);
        return p.x().signum() == 0 && p.y().equals(BigInteger.ONE);
    }

    @Override
    public BigInteger xCoordinate(byte[] point) {
        return decode(point).x();
    }

    // ------------------------------------------------------------ 点运算

    private Point addPoints(Point p, Point q) {
        BigInteger x1 = p.x();
        BigInteger y1 = p.y();
        BigInteger x2 = q.x();
        BigInteger y2 = q.y();
        BigInteger k = D.multiply(x1).multiply(x2).multiply(y1).multiply(y2).mod(P);
        BigInteger x3 = x1.multiply(y2).add(x2.multiply(y1)).mod(P)
                .multiply(BigInteger.ONE.add(k).mod(P).modInverse(P)).mod(P);
        BigInteger y3 = y1.multiply(y2).add(x1.multiply(x2)).mod(P)
                .multiply(BigInteger.ONE.subtract(k).mod(P).modInverse(P)).mod(P);
        return new Point(x3, y3);
    }

    private Point multiply(Point point, BigInteger scalar) {
        Point result = IDENTITY_POINT;
        Point addend = point;
        BigInteger k = scalar;
        while (k.signum() > 0) {
            if (k.testBit(0)) {
                result = addPoints(result, addend);
            }
            addend = addPoints(addend, addend);
            k = k.shiftRight(1);
        }
        return result;
    }

    /** 压缩编码：32 字节小端 y，最高位存放 x 的奇偶 */
    private byte[] encode(Point point) {
        byte[] out = toLe32(point.y());
        if (point.x().testBit(0)) {
            out[31] |= (byte) 0x80;
        }
        return out;
    }

    private Point decode(byte[] encoded) {
        if (encoded.length != 32) {
            throw new CustodyException("POINT_INVALID", "ed25519 点必须为 32 字节");
        }
        byte[] copy = encoded.clone();
        boolean xOdd = (copy[31] & 0x80) != 0;
        copy[31] &= 0x7F;
        BigInteger y = fromLe(copy);
        if (y.compareTo(P) >= 0) {
            throw new CustodyException("POINT_INVALID", "ed25519 y 坐标超出域");
        }
        return new Point(recoverX(y, xOdd), y);
    }

    /** 由 y 与 x 的奇偶恢复 x，解 x² = (y²-1)/(d·y²+1) */
    private static BigInteger recoverX(BigInteger y, boolean xOdd) {
        BigInteger y2 = y.multiply(y).mod(P);
        BigInteger numerator = y2.subtract(BigInteger.ONE).mod(P);
        BigInteger denominator = D.multiply(y2).add(BigInteger.ONE).mod(P);
        BigInteger x2 = numerator.multiply(denominator.modInverse(P)).mod(P);
        BigInteger x = sqrtModP(x2);
        if (x.testBit(0) != xOdd) {
            x = P.subtract(x);
        }
        return x;
    }

    /** p ≡ 5 (mod 8) 时的模平方根 */
    private static BigInteger sqrtModP(BigInteger value) {
        BigInteger x = value.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P);
        if (!x.multiply(x).mod(P).equals(value.mod(P))) {
            x = x.multiply(SQRT_M1).mod(P);
        }
        if (!x.multiply(x).mod(P).equals(value.mod(P))) {
            throw new CustodyException("POINT_INVALID", "该值不是二次剩余，无法恢复点");
        }
        return x;
    }

    private static byte[] toLe32(BigInteger value) {
        byte[] be = value.toByteArray();
        byte[] out = new byte[32];
        for (int i = 0; i < 32 && i < be.length; i++) {
            out[i] = be[be.length - 1 - i];
        }
        return out;
    }

    private static BigInteger fromLe(byte[] le) {
        byte[] be = new byte[le.length];
        for (int i = 0; i < le.length; i++) {
            be[i] = le[le.length - 1 - i];
        }
        return new BigInteger(1, be);
    }
}