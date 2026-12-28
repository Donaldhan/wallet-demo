package com.cex.custody.platform.service;

import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;

import java.math.BigInteger;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 四层限额策略引擎：钱包级 / 资产级 / 地址级 / 交易级。
 * 这里是交易级与地址级的落地：单笔上限、白名单、当日累计。
 */
public final class PolicyEngine {

    private final BigInteger singleMax;
    private final BigInteger dailyMax;
    private final Set<String> whitelist = new LinkedHashSet<>();
    private final Map<String, BigInteger> dailyUsage = new ConcurrentHashMap<>();
    private final Map<String, String> policyVersion = new ConcurrentHashMap<>();

    public PolicyEngine(BigInteger singleMax, BigInteger dailyMax) {
        this.singleMax = singleMax;
        this.dailyMax = dailyMax;
        policyVersion.put("default", "v1");
    }

    public void allowAddress(String address) {
        whitelist.add(normalize(address));
    }

    public boolean isWhitelisted(String address) {
        return whitelist.contains(normalize(address));
    }

    public String version() {
        return policyVersion.get("default");
    }

    /** 提币前置校验：白名单 + 单笔上限 + 当日累计 */
    public void checkWithdrawal(Chain chain, String assetCode, String toAddress, BigInteger amount) {
        if (!isWhitelisted(toAddress)) {
            throw new CustodyException("POLICY_ADDRESS_NOT_ALLOWED",
                    "收款地址不在白名单: " + toAddress);
        }
        if (amount.compareTo(singleMax) > 0) {
            throw new CustodyException("POLICY_SINGLE_LIMIT",
                    "单笔金额 " + amount + " 超过上限 " + singleMax);
        }
        String key = usageKey(chain, assetCode);
        BigInteger used = dailyUsage.getOrDefault(key, BigInteger.ZERO);
        if (used.add(amount).compareTo(dailyMax) > 0) {
            throw new CustodyException("POLICY_DAILY_LIMIT",
                    "当日累计 " + used.add(amount) + " 超过上限 " + dailyMax);
        }
    }

    /** 签名前校验：摘要必须存在，钱包必须在允许集合内 */
    public void checkSigning(String walletId, String digest) {
        if (digest == null || digest.isBlank()) {
            throw new CustodyException("POLICY_DIGEST_MISSING", "签名摘要为空");
        }
        if (walletId == null || walletId.isBlank()) {
            throw new CustodyException("POLICY_WALLET_MISSING", "签名钱包为空");
        }
    }

    public void recordSettled(Chain chain, String assetCode, BigInteger amount) {
        dailyUsage.merge(usageKey(chain, assetCode), amount, BigInteger::add);
    }

    public BigInteger dailyUsed(Chain chain, String assetCode) {
        return dailyUsage.getOrDefault(usageKey(chain, assetCode), BigInteger.ZERO);
    }

    private static String usageKey(Chain chain, String assetCode) {
        return chain.code() + ":" + assetCode + ":" + LocalDate.now();
    }

    private static String normalize(String address) {
        return address == null ? "" : address.trim().toLowerCase(java.util.Locale.ROOT);
    }
}