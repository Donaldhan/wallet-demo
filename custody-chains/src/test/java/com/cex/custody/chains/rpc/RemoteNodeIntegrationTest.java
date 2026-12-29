package com.cex.custody.chains.rpc;

import com.cex.custody.core.Chain;
import com.cex.custody.core.chain.ChainNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实节点连通性用例。默认跳过，只有显式提供环境变量时才执行：
 *
 *   BTC_RPC_URL=http://127.0.0.1:8332 BTC_RPC_USER=... BTC_RPC_PASSWORD=... \
 *   ETH_RPC_URL=http://127.0.0.1:8545 \
 *   SOL_RPC_URL=http://127.0.0.1:8899 \
 *   mvn -pl custody-chains test -Dtest=RemoteNodeIntegrationTest
 *
 * 用例只读（只查高度），不会广播任何交易，可安全指向测试网。
 */
class RemoteNodeIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "BTC_RPC_URL", matches = ".+")
    void bitcoinCoreNodeIsReachable() {
        NodeConfig config = withBasicAuth(NodeConfig.remote(env("BTC_RPC_URL")));
        ChainNode node = ChainNodeFactory.remote(Chain.BTC, config, TokenAssets.empty());
        assertTrue(node.latestHeight() > 0);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ETH_RPC_URL", matches = ".+")
    void evmNodeIsReachable() {
        ChainNode node = ChainNodeFactory.remote(Chain.ETH,
                NodeConfig.remote(env("ETH_RPC_URL")), TokenAssets.empty());
        assertTrue(node.latestHeight() >= 0);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SOL_RPC_URL", matches = ".+")
    void solanaNodeIsReachable() {
        ChainNode node = ChainNodeFactory.remote(Chain.SOL,
                NodeConfig.remote(env("SOL_RPC_URL")), TokenAssets.empty());
        assertTrue(node.latestHeight() > 0);
    }

    private static NodeConfig withBasicAuth(NodeConfig config) {
        String user = env("BTC_RPC_USER");
        return user == null ? config : config.withAuth(user, env("BTC_RPC_PASSWORD"));
    }

    private static String env(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value;
    }
}