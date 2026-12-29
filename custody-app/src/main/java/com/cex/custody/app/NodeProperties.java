package com.cex.custody.app;

import com.cex.custody.chains.rpc.NodeConfig;
import com.cex.custody.core.Chain;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 节点接入配置（custody.node.*）。
 *
 * mode=mock 时不发起任何网络请求，进程可直接启动；
 * mode=remote 时必须为三条链都配置 url，否则启动即失败（拒绝静默降级）。
 */
@ConfigurationProperties(prefix = "custody.node")
public class NodeProperties {

    /** mock | remote */
    private String mode = NodeConfig.MOCK;
    private int timeoutMs = 5_000;
    private int retries = 2;
    /** scantxoutset | listunspent */
    private String btcBalanceSource = "scantxoutset";
    /** key 为链编码：BTC / ETH / SOL */
    private Map<String, Endpoint> endpoints = new LinkedHashMap<>();
    /** 合约地址 / SPL mint -> 资产编码，对应 chain_asset 配置 */
    private Map<String, String> tokens = new LinkedHashMap<>();

    /** @return 空 Map 表示所有链都走模拟节点 */
    public Map<Chain, NodeConfig> toNodeConfigs() {
        Map<Chain, NodeConfig> configs = new EnumMap<>(Chain.class);
        if (!NodeConfig.REMOTE.equalsIgnoreCase(mode)) {
            return configs;
        }
        for (Chain chain : Chain.values()) {
            Endpoint endpoint = endpoints.get(chain.code());
            if (endpoint == null || endpoint.getUrl() == null || endpoint.getUrl().isBlank()) {
                throw new IllegalStateException(
                        "custody.node.mode=remote，但缺少 custody.node.endpoints." + chain.code() + ".url");
            }
            configs.put(chain, new NodeConfig(NodeConfig.REMOTE, endpoint.getUrl(), endpoint.getUser(),
                    endpoint.getPassword(), endpoint.getApiKey(), endpoint.getApiKeyHeader(),
                    timeoutMs, retries, btcBalanceSource));
        }
        return configs;
    }

    public Map<String, String> tokenAssets() {
        return tokens == null ? Map.of() : tokens;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public int getRetries() {
        return retries;
    }

    public void setRetries(int retries) {
        this.retries = retries;
    }

    public String getBtcBalanceSource() {
        return btcBalanceSource;
    }

    public void setBtcBalanceSource(String btcBalanceSource) {
        this.btcBalanceSource = btcBalanceSource;
    }

    public Map<String, Endpoint> getEndpoints() {
        return endpoints;
    }

    public void setEndpoints(Map<String, Endpoint> endpoints) {
        this.endpoints = endpoints;
    }

    public Map<String, String> getTokens() {
        return tokens;
    }

    public void setTokens(Map<String, String> tokens) {
        this.tokens = tokens;
    }

    public static class Endpoint {

        private String url;
        private String user;
        private String password;
        private String apiKey;
        private String apiKeyHeader;

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUser() {
            return user;
        }

        public void setUser(String user) {
            this.user = user;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getApiKeyHeader() {
            return apiKeyHeader;
        }

        public void setApiKeyHeader(String apiKeyHeader) {
            this.apiKeyHeader = apiKeyHeader;
        }
    }
}