package com.cex.custody.chains.rpc;

import com.cex.custody.core.Chain;
import com.cex.custody.core.chain.ChainNode;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.http.HttpService;

/**
 * 真实节点装配入口。
 *
 * 只负责把「链 + 连接参数」变成 ChainNode；mock 模式的节点需要 ChainRegistry，
 * 属于平台装配层的职责，因此不在本类内做分支。
 */
public final class ChainNodeFactory {

    private ChainNodeFactory() {
    }

    public static ChainNode remote(Chain chain, NodeConfig config, TokenAssets assets) {
        if (!config.isRemote()) {
            throw new IllegalArgumentException("非 remote 模式不应调用 ChainNodeFactory.remote: " + chain);
        }
        return switch (chain) {
            case BTC -> new BitcoinCoreNode(new HttpJsonRpcTransport(config), config.btcBalanceSource());
            case ETH -> new EvmJsonRpcNode(Web3j.build(new HttpService(config.url())), assets);
            case SOL -> new SolanaJsonRpcNode(new HttpJsonRpcTransport(config), assets);
        };
    }
}