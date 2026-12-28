package com.cex.custody.core;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * 金额换算：数据库统一存 DECIMAL(38,0) 原始最小单位，接口层接受十进制字符串。
 * 禁止使用 double/float 参与任何金额计算。
 */
public final class Amounts {

    private static final BigInteger THIRTY_EIGHT_DIGITS = BigInteger.TEN.pow(38);

    private Amounts() {
    }

    /** 十进制字符串 -> 原始最小单位，例如 "1.5" + 8 -> 150000000 */
    public static BigInteger parseDecimal(String amount, int decimals) {
        if (amount == null || amount.isBlank()) {
            throw new CustodyException("AMOUNT_INVALID", "金额为空");
        }
        BigDecimal value = new BigDecimal(amount.trim());
        if (value.signum() < 0) {
            throw new CustodyException("AMOUNT_INVALID", "金额不能为负: " + amount);
        }
        BigInteger base = value.movePointRight(decimals).toBigIntegerExact();
        checkRange(base);
        return base;
    }

    /** 原始最小单位 -> 十进制字符串，例如 150000000 + 8 -> "1.5" */
    public static String format(BigInteger baseUnits, int decimals) {
        return new BigDecimal(baseUnits, decimals).stripTrailingZeros().toPlainString();
    }

    /** DECIMAL(38,0) 上限校验，防止入库溢出 */
    public static void checkRange(BigInteger value) {
        if (value.signum() < 0) {
            throw new CustodyException("AMOUNT_NEGATIVE", "金额不能为负: " + value);
        }
        if (value.compareTo(THIRTY_EIGHT_DIGITS) >= 0) {
            throw new CustodyException("AMOUNT_OVERFLOW", "金额超出 DECIMAL(38,0) 范围: " + value);
        }
    }

    public static BigInteger requirePositive(BigInteger value, String field) {
        if (value == null || value.signum() <= 0) {
            throw new CustodyException("AMOUNT_INVALID", field + " 必须大于 0");
        }
        checkRange(value);
        return value;
    }
}