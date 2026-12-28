package com.cex.custody.core;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 摘要与十六进制工具。所有交易摘要统一使用 SHA-256 作为业务绑定摘要，
 * 链上真实签名摘要（BIP-143 / keccak）由链适配器单独计算。
 */
public final class Hashing {

    private static final HexFormat HEX = HexFormat.of();

    private Hashing() {
    }

    public static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256", e);
        }
    }

    public static String sha256Hex(byte[] input) {
        return HEX.formatHex(sha256(input));
    }

    public static String hex(byte[] input) {
        return HEX.formatHex(input);
    }

    public static byte[] unhex(String hex) {
        String normalized = hex.startsWith("0x") || hex.startsWith("0X") ? hex.substring(2) : hex;
        return HEX.parseHex(normalized);
    }
}