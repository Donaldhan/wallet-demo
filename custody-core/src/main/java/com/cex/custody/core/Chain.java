package com.cex.custody.core;

/**
 * 支持的链。与数据库 blockchain_network.chain_code 保持一致。
 */
public enum Chain {
    BTC("BTC", "Bitcoin", 8, "satoshi"),
    ETH("ETH", "Ethereum", 18, "wei"),
    SOL("SOL", "Solana", 9, "lamport");

    private final String code;
    private final String displayName;
    private final int nativeDecimals;
    private final String baseUnitName;

    Chain(String code, String displayName, int nativeDecimals, String baseUnitName) {
        this.code = code;
        this.displayName = displayName;
        this.nativeDecimals = nativeDecimals;
        this.baseUnitName = baseUnitName;
    }

    public String code() {
        return code;
    }

    public String displayName() {
        return displayName;
    }

    /** 原生币精度：BTC=8，ETH=18，SOL=9 */
    public int nativeDecimals() {
        return nativeDecimals;
    }

    /** 最小单位名称，用于日志与审计 */
    public String baseUnitName() {
        return baseUnitName;
    }

    public static Chain of(String code) {
        for (Chain c : values()) {
            if (c.code.equalsIgnoreCase(code)) {
                return c;
            }
        }
        throw new CustodyException("CHAIN_UNSUPPORTED", "不支持的链: " + code);
    }
}