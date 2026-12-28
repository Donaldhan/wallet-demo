package com.cex.custody.platform.service;

import com.cex.custody.chains.evm.EvmAdapter;
import com.cex.custody.chains.sol.SolPrograms;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.ChainAdapter;
import com.cex.custody.core.chain.DecodedTx;
import com.cex.custody.core.chain.TransferRequest;

import java.util.Locale;
import java.util.Objects;

/**
 * 交易意图比对：签名平台独立解码出的字段必须与业务单逐项一致，
 * 任何一项不符立即拒绝，这是「不信任业务系统传入摘要」的落地方式。
 */
public final class TransferVerifier {

    private TransferVerifier() {
    }

    public static void verify(ChainAdapter adapter, TransferRequest request, DecodedTx decoded) {
        Chain chain = adapter.chain();

        if (!request.amount().equals(decoded.amount())) {
            throw new CustodyException("INTENT_MISMATCH",
                    "金额不一致：业务 " + request.amount() + "，交易 " + decoded.amount());
        }
        if (request.isNativeAsset()) {
            if (decoded.contractAddress() != null) {
                throw new CustodyException("INTENT_MISMATCH",
                        "原生资产交易不应包含合约地址：" + decoded.contractAddress());
            }
        } else if (decoded.contractAddress() == null
                || !decoded.contractAddress().equalsIgnoreCase(request.contractAddress())) {
            throw new CustodyException("INTENT_MISMATCH",
                    "合约地址不一致：业务 " + request.contractAddress() + "，交易 " + decoded.contractAddress());
        }

        if (chain == Chain.SOL && !request.isNativeAsset()) {
            // SPL 转账的收款方是关联代币账户，需由业务收款地址派生后比对
            String expectedAta = SolPrograms.associatedTokenAccount(
                    request.toAddress(), request.contractAddress());
            if (!expectedAta.equals(decoded.toAddress())) {
                throw new CustodyException("INTENT_MISMATCH",
                        "SPL 目标账户不一致：期望 " + expectedAta + "，交易 " + decoded.toAddress());
            }
        } else if (!normalize(request.toAddress()).equals(normalize(decoded.toAddress()))) {
            throw new CustodyException("INTENT_MISMATCH",
                    "收款地址不一致：业务 " + request.toAddress() + "，交易 " + decoded.toAddress());
        }

        if (decoded.fromAddress() != null
                && !normalize(request.fromAddress()).equals(normalize(decoded.fromAddress()))) {
            throw new CustodyException("INTENT_MISMATCH",
                    "付款地址不一致：业务 " + request.fromAddress() + "，交易 " + decoded.fromAddress());
        }

        if (adapter instanceof EvmAdapter evm) {
            if (decoded.chainId() == null || decoded.chainId() != evm.chainId()) {
                throw new CustodyException("INTENT_MISMATCH",
                        "chainId 不一致：期望 " + evm.chainId() + "，交易 " + decoded.chainId());
            }
            if (!Objects.equals(decoded.nonce(), request.nonce())) {
                throw new CustodyException("INTENT_MISMATCH",
                        "nonce 不一致：业务 " + request.nonce() + "，交易 " + decoded.nonce());
            }
        }
    }

    private static String normalize(String address) {
        return address == null ? "" : address.trim().toLowerCase(Locale.ROOT);
    }
}