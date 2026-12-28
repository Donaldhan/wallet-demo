package com.cex.custody.mpc;

import java.math.BigInteger;

/**
 * 椭圆曲线点运算的抽象。只暴露阈值签名协议需要的操作，
 * 所有点都以其压缩编码（byte[]）传递，避免上层依赖具体曲线库。
 */
public interface Group {

    /** 曲线名，与 key_set.curve_name 对应 */
    String name();

    /** 群的阶（标量域大小），所有标量运算都在模 order 下进行 */
    BigInteger order();

    /** 生成元编码 */
    byte[] generator();

    /** 单位元编码（无穷远点 / 单位点） */
    byte[] identity();

    byte[] add(byte[] a, byte[] b);

    byte[] mul(byte[] point, BigInteger scalar);

    /** 基点倍乘：k*G */
    byte[] mulG(BigInteger scalar);

    /** 点是否为单位元 */
    boolean isIdentity(byte[] point);

    /** 点的 x 坐标（ECDSA 需要 r = R.x mod n） */
    BigInteger xCoordinate(byte[] point);

    /** 标量规约到 [0, order) */
    default BigInteger scalar(BigInteger value) {
        BigInteger reduced = value.mod(order());
        return reduced.signum() < 0 ? reduced.add(order()) : reduced;
    }
}