package com.cex.custody.chains.rpc;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 合约地址 / SPL mint 到业务资产编码的映射（对应数据库 chain_asset 配置）。
 *
 * 扫描器只负责还原链上事实，资产编码必须由配置决定；
 * 未配置的合约回落为合约地址本身，避免把未知 Token 错记到某个资产科目上。
 */
public final class TokenAssets {

    private final Map<String, String> byContract;
    private final Set<String> configured;

    public TokenAssets(Map<String, String> source) {
        Map<String, String> copy = new LinkedHashMap<>();
        Set<String> keys = new LinkedHashSet<>();
        if (source != null) {
            source.forEach((contract, asset) -> {
                if (contract == null || asset == null) {
                    return;
                }
                keys.add(contract);
                copy.put(contract, asset);
                copy.put(contract.toLowerCase(Locale.ROOT), asset);
            });
        }
        this.byContract = Map.copyOf(copy);
        this.configured = Set.copyOf(keys);
    }

    public static TokenAssets empty() {
        return new TokenAssets(Map.of());
    }

    /** 配置中声明的合约地址 / mint 原始写法 */
    public Set<String> contracts() {
        return configured;
    }

    public String assetOf(String contract, String nativeAsset) {
        if (contract == null || contract.isBlank()) {
            return nativeAsset;
        }
        String asset = byContract.get(contract);
        if (asset == null) {
            asset = byContract.get(contract.toLowerCase(Locale.ROOT));
        }
        return asset == null ? contract : asset;
    }
}