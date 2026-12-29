package com.cex.custody.platform;

import com.cex.custody.core.Chain;

import java.math.BigInteger;
import java.util.Map;

/**
 * 平台运行参数。全部显式配置，禁止散落在业务代码里的魔法值。
 *
 * @param evmChainId            EVM 链 ID（EIP-1559 签名绑定）
 * @param requiredConfirmations 各链入账确认数（与 blockchain_network.confirm_blocks 对齐）
 * @param defaultFeeLimit       各链默认手续费上限
 * @param bitcoinFeeRate        BTC 费率 sat/vB
 * @param mpcThreshold          MPC 阈值 m
 * @param mpcParticipants       MPC 参与方 n
 * @param hsmPassphrase         HSM 主密钥口令（演示用，生产应来自密钥管理服务）
 * @param withdrawalSingleMax   单笔提币上限
 * @param reorgDepth            重组时回退的区块数（只保留最新区块哈希，无法精确定位分叉点）
 */
public record PlatformConfig(
        long evmChainId,
        Map<Chain, Integer> requiredConfirmations,
        Map<Chain, BigInteger> defaultFeeLimit,
        int bitcoinFeeRate,
        int mpcThreshold,
        int mpcParticipants,
        String hsmPassphrase,
        BigInteger withdrawalSingleMax,
        int reorgDepth) {

    public PlatformConfig {
        reorgDepth = reorgDepth <= 0 ? 6 : reorgDepth;
    }

    /** 兼容旧调用：重组回退深度默认 6（与 BTC 入账确认数一致） */
    public PlatformConfig(long evmChainId, Map<Chain, Integer> requiredConfirmations,
                          Map<Chain, BigInteger> defaultFeeLimit, int bitcoinFeeRate,
                          int mpcThreshold, int mpcParticipants, String hsmPassphrase,
                          BigInteger withdrawalSingleMax) {
        this(evmChainId, requiredConfirmations, defaultFeeLimit, bitcoinFeeRate, mpcThreshold,
                mpcParticipants, hsmPassphrase, withdrawalSingleMax, 6);
    }

    public int confirmations(Chain chain) {
        return requiredConfirmations.getOrDefault(chain, 1);
    }

    public BigInteger feeLimit(Chain chain) {
        BigInteger limit = defaultFeeLimit.get(chain);
        if (limit == null) {
            throw new IllegalStateException("缺少默认手续费上限配置: " + chain);
        }
        return limit;
    }

    /** 演示环境默认参数：确认数与 sql/06_init_data.sql 保持一致 */
    public static PlatformConfig standalone() {
        return new PlatformConfig(
                1L,
                Map.of(Chain.BTC, 6, Chain.ETH, 3, Chain.SOL, 3),
                Map.of(Chain.BTC, BigInteger.valueOf(100_000L),
                        Chain.ETH, BigInteger.valueOf(21_000L).multiply(BigInteger.valueOf(20_000_000_000L)),
                        Chain.SOL, BigInteger.valueOf(10_000L)),
                10,
                2,
                3,
                "custody-demo-hsm-passphrase",
                new BigInteger("100000000000000000000"),
                6);
    }
}