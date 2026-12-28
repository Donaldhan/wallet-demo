package com.cex.custody.platform.domain;

import com.cex.custody.core.Chain;

/**
 * 钱包实例：一条链 + 一个安全域 + 一套密钥集。
 * address 由 keySetId 对应的 DKG 公钥派生，私钥从不存在于任何单点。
 *
 * @param ownerRef 用户充值地址指向 userId；平台钱包为 null
 */
public record Wallet(String walletId, Chain chain, String domainCode, String address,
                     byte[] publicKey, String keySetId, String ownerRef, boolean depositEnabled) {

    public boolean isDepositAddress() {
        return ownerRef != null && depositEnabled;
    }
}