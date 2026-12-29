package com.cex.custody.chains.rpc;

import java.util.Locale;

/**
 * 单链节点连接参数。
 *
 * @param mode             mock | remote；mock 表示使用本地模拟节点，不发起任何网络请求
 * @param url              JSON-RPC 地址（remote 必填），例如 http://127.0.0.1:8332
 * @param user             Basic Auth 用户名（Bitcoin Core 常用）
 * @param password         Basic Auth 密码
 * @param apiKey           托管节点 API Key；apiKeyHeader 为 Authorization 时自动加 Bearer 前缀
 * @param apiKeyHeader     API Key 请求头名，默认 X-API-KEY
 * @param timeoutMs        连接与读超时（毫秒）
 * @param retries          网络级失败的重试次数（不包含 JSON-RPC 业务错误）
 * @param btcBalanceSource BTC 余额来源：scantxoutset（默认，不需要钱包）或 listunspent（需要钱包导入地址）
 */
public record NodeConfig(
        String mode,
        String url,
        String user,
        String password,
        String apiKey,
        String apiKeyHeader,
        int timeoutMs,
        int retries,
        String btcBalanceSource) {

    public static final String MOCK = "mock";
    public static final String REMOTE = "remote";

    public NodeConfig {
        mode = (mode == null || mode.isBlank()) ? MOCK : mode.trim().toLowerCase(Locale.ROOT);
        apiKeyHeader = (apiKeyHeader == null || apiKeyHeader.isBlank()) ? "X-API-KEY" : apiKeyHeader;
        timeoutMs = timeoutMs <= 0 ? 5_000 : timeoutMs;
        retries = Math.max(0, retries);
        btcBalanceSource = (btcBalanceSource == null || btcBalanceSource.isBlank())
                ? BitcoinCoreNode.BALANCE_SCAN : btcBalanceSource.trim().toLowerCase(Locale.ROOT);
        if (REMOTE.equals(mode) && (url == null || url.isBlank())) {
            throw new IllegalArgumentException("remote 节点必须配置 url");
        }
    }

    public static NodeConfig mock() {
        return new NodeConfig(MOCK, null, null, null, null, null, 5_000, 2,
                BitcoinCoreNode.BALANCE_SCAN);
    }

    public static NodeConfig remote(String url) {
        return new NodeConfig(REMOTE, url, null, null, null, null, 5_000, 2,
                BitcoinCoreNode.BALANCE_SCAN);
    }

    public boolean isRemote() {
        return REMOTE.equals(mode);
    }

    public NodeConfig withAuth(String user, String password) {
        return new NodeConfig(mode, url, user, password, apiKey, apiKeyHeader, timeoutMs, retries,
                btcBalanceSource);
    }

    public NodeConfig withApiKey(String apiKey, String header) {
        return new NodeConfig(mode, url, user, password, apiKey, header, timeoutMs, retries,
                btcBalanceSource);
    }
}