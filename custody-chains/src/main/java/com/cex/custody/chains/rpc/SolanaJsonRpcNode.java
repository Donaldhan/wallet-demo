package com.cex.custody.chains.rpc;

import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.ChainNode;
import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.core.chain.ChainScanner;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Solana JSON-RPC 节点实现。
 *
 * 方法映射：
 *   广播        sendTransaction(base64)
 *   状态        getSignatureStatuses（直接映射 processed / confirmed / finalized，不用 slot 差值伪造确认数）
 *   余额        getBalance / getTokenAccountsByOwner（Token Program + Token-2022，commitment=finalized）
 *   扫描        getBlock(jsonParsed, maxSupportedTransactionVersion=0)
 *
 * 高度口径：统一使用 slot。getBlock 只接受 slot，用 blockHeight 做游标会与取块参数错位。
 * 被跳过的 slot 由 blockHash 返回 "skipped:<slot>"、scanBlock 返回空列表表达，游标可正常前进；
 * 「区块数据暂不可用」（-32004 等）不当作跳过，抛 SOL_BLOCK_UNAVAILABLE 让扫描器重试。
 *
 * 扫描事实分两层：
 *   - 指令层（{@link SolTransactionParser}）：交易执行了哪些 SOL / SPL 转账
 *   - 余额层（{@link SolTokenBalanceParser}）：账户实际发生了什么变化
 * 充值入账只依赖「交易成功 + 收款方资产确实增加」，不依赖按金额相等猜测付款方。
 */
public final class SolanaJsonRpcNode implements ChainNode {

    private static final String CHAIN_CODE = Chain.SOL.code();
    /** getBlock 遇到被跳过 / 已裁剪的 slot */
    private static final int SLOT_SKIPPED = -32007;
    private static final int SLOT_MISSING = -32009;

    private static final Map<String, Object> FINALIZED = Map.of("commitment", "finalized");
    private static final Map<String, Object> JSON_PARSED_FINALIZED =
            Map.of("encoding", "jsonParsed", "commitment", "finalized");

    private final JsonRpcTransport transport;
    private final TokenAssets assets;

    public SolanaJsonRpcNode(JsonRpcTransport transport) {
        this(transport, TokenAssets.empty());
    }

    public SolanaJsonRpcNode(JsonRpcTransport transport, TokenAssets assets) {
        this.transport = transport;
        this.assets = assets == null ? TokenAssets.empty() : assets;
    }

    // ------------------------------------------------------------ 广播与状态

    @Override
    public String broadcast(byte[] rawTx) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("encoding", "base64");
        config.put("preflightCommitment", "confirmed");
        JsonNode result = transport.call("sendTransaction",
                List.of(Base64.getEncoder().encodeToString(rawTx), config));
        String signature = result.asText(null);
        if (signature == null || signature.isBlank()) {
            throw new CustodyException("BROADCAST_REJECTED", "节点未返回交易签名");
        }
        return signature;
    }

    @Override
    public int confirmations(String txHash) {
        ChainRpc.TxStatus status = status(txHash);
        return status.found() ? status.confirmations() : -1;
    }

    @Override
    public ChainRpc.TxStatus status(String txHash) {
        JsonNode result = transport.call("getSignatureStatuses",
                List.of(List.of(txHash), Map.of("searchTransactionHistory", true)));
        JsonNode value = result.path("value");
        if (!value.isArray() || value.isEmpty() || value.get(0).isNull()) {
            return ChainRpc.TxStatus.notFound(txHash);
        }
        JsonNode status = value.get(0);
        long slot = status.path("slot").asLong(0);
        // confirmations 在 finalized 后为 null，未 finalize 时可能为 0；
        // 这里保留节点原值，最终性由 finality 表达，不再用 slot 差值伪造确认数
        int confirmations = status.path("confirmations").isNumber()
                ? status.path("confirmations").asInt() : 0;
        boolean reverted = !status.path("err").isNull() && !status.path("err").isMissingNode();
        return new ChainRpc.TxStatus(txHash, true, confirmations, null, slot, reverted,
                finalityOf(status, reverted));
    }

    private static ChainRpc.Finality finalityOf(JsonNode status, boolean reverted) {
        if (reverted) {
            return ChainRpc.Finality.FAILED;
        }
        String confirmationStatus = status.path("confirmationStatus").asText("");
        return switch (confirmationStatus) {
            case "processed" -> ChainRpc.Finality.PROCESSED;
            case "confirmed" -> ChainRpc.Finality.CONFIRMED;
            case "finalized" -> ChainRpc.Finality.FINALIZED;
            default -> ChainRpc.Finality.UNKNOWN;
        };
    }

    @Override
    public long latestHeight() {
        return transport.call("getSlot", List.of(FINALIZED)).asLong();
    }

    @Override
    public String blockHash(long height) {
        JsonNode block = getBlock(height);
        if (block == null) {
            return "skipped:" + height;
        }
        String hash = block.path("blockhash").asText(null);
        return hash == null ? "skipped:" + height : hash;
    }

    // ------------------------------------------------------------ 余额

    /**
     * 余额统一按 finalized 口径返回（可入账余额），与区块扫描口径一致。
     * 待确认展示应使用交易状态接口，而不是本方法。
     */
    @Override
    public BigInteger balance(String address, String contractAddress) {
        if (contractAddress == null || contractAddress.isBlank()) {
            JsonNode result = transport.call("getBalance", List.of(address, FINALIZED));
            return result.path("value").bigIntegerValue();
        }
        BigInteger total = BigInteger.ZERO;
        // mint 过滤只覆盖 Token Program；Token-2022 必须按 programId 查询后在本地按 mint 过滤
        total = total.add(sumMintAccounts(transport.call("getTokenAccountsByOwner",
                List.of(address, Map.of("mint", contractAddress), JSON_PARSED_FINALIZED)),
                contractAddress));
        total = total.add(sumMintAccounts(transport.call("getTokenAccountsByOwner",
                List.of(address, Map.of("programId", SolTransactionParser.TOKEN_2022_PROGRAM),
                        JSON_PARSED_FINALIZED)),
                contractAddress));
        return total;
    }

    private static BigInteger sumMintAccounts(JsonNode result, String mint) {
        BigInteger total = BigInteger.ZERO;
        for (JsonNode account : result.path("value")) {
            JsonNode info = account.path("account").path("data").path("parsed").path("info");
            if (!mint.equals(info.path("mint").asText())) {
                continue;
            }
            JsonNode amount = info.path("tokenAmount").path("amount");
            if (amount.isTextual() || amount.isNumber()) {
                total = total.add(new BigInteger(amount.asText()));
            }
        }
        return total;
    }

    // ------------------------------------------------------------ 区块扫描

    @Override
    public List<ChainScanner.RawChainEvent> scanBlock(long height) {
        JsonNode block = getBlock(height);
        if (block == null) {
            return List.of();
        }
        String blockHash = block.path("blockhash").asText(null);
        List<ChainScanner.RawChainEvent> events = new ArrayList<>();

        for (JsonNode entry : block.path("transactions")) {
            if (failed(entry)) {
                // 失败交易不改变账户状态，不产生任何转账事实
                continue;
            }
            String txHash = entry.path("transaction").path("signatures").path(0).asText(null);
            if (txHash == null) {
                continue;
            }
            List<SolTokenBalanceParser.TokenDelta> deltas = SolTokenBalanceParser.parse(entry);
            Map<String, SolTokenBalanceParser.TokenDelta> byTokenAccount = byTokenAccount(deltas);
            Set<String> explained = new HashSet<>();
            int index = 0;

            for (SolTransactionParser.Transfer transfer : SolTransactionParser.parse(entry)) {
                if (transfer.nativeSol()) {
                    events.add(new ChainScanner.RawChainEvent(CHAIN_CODE, txHash, index++,
                            transfer.source(), transfer.destination(), CHAIN_CODE, null,
                            transfer.amount(), height, blockHash,
                            payload("system.transfer", transfer.path(), transfer.instructionIndex(), null),
                            ChainScanner.EventType.TRANSFER, null));
                    continue;
                }
                // SPL：接收方必须能从余额变化定位到 owner，否则交给余额兜底
                SolTokenBalanceParser.TokenDelta received = byTokenAccount.get(transfer.destination());
                String to = received == null ? null : received.owner();
                if (to == null) {
                    continue;
                }
                SolTokenBalanceParser.TokenDelta spent = byTokenAccount.get(transfer.source());
                String from = spent != null ? spent.owner() : transfer.authority();
                String mint = transfer.mint() != null ? transfer.mint() : received.mint();
                if (mint == null) {
                    continue;
                }
                // fee-on-transfer 等场景以实际到账为准
                BigInteger amount = received.delta().signum() > 0 ? received.delta() : transfer.amount();
                events.add(new ChainScanner.RawChainEvent(CHAIN_CODE, txHash, index++, from, to,
                        assets.assetOf(mint, CHAIN_CODE), mint, amount, height, blockHash,
                        payload("spl-token." + transfer.type(), transfer.path(),
                                transfer.instructionIndex(), mint),
                        ChainScanner.EventType.TRANSFER, null));
                explained.add(transfer.destination());
            }

            // 未被指令解释的正向余额变化（Mint / DEX / 其他程序）：只记录「谁收到了」，不虚构付款方
            for (SolTokenBalanceParser.TokenDelta delta : deltas) {
                if (delta.delta().signum() <= 0) {
                    continue;
                }
                if (delta.tokenAccount() != null && explained.contains(delta.tokenAccount())) {
                    continue;
                }
                events.add(new ChainScanner.RawChainEvent(CHAIN_CODE, txHash, index++, null,
                        delta.owner(), assets.assetOf(delta.mint(), CHAIN_CODE), delta.mint(),
                        delta.delta(), height, blockHash,
                        payload("spl-token.balance-delta", null, -1, delta.mint(), delta),
                        ChainScanner.EventType.TRANSFER, null));
            }
        }
        return events;
    }

    private static boolean failed(JsonNode entry) {
        JsonNode meta = entry.path("meta");
        return meta.isObject() && !meta.path("err").isNull() && !meta.path("err").isMissingNode();
    }

    private static Map<String, SolTokenBalanceParser.TokenDelta> byTokenAccount(
            List<SolTokenBalanceParser.TokenDelta> deltas) {
        Map<String, SolTokenBalanceParser.TokenDelta> map = new HashMap<>();
        for (SolTokenBalanceParser.TokenDelta delta : deltas) {
            if (delta.tokenAccount() != null) {
                map.put(delta.tokenAccount(), delta);
            }
        }
        return map;
    }

    private static String payload(String type, String path, int instructionIndex, String mint) {
        StringBuilder json = new StringBuilder("{\"type\":\"").append(type).append('"');
        if (path != null) {
            json.append(",\"path\":\"").append(path).append('"');
        }
        if (instructionIndex >= 0) {
            json.append(",\"instructionIndex\":").append(instructionIndex);
        }
        if (mint != null) {
            json.append(",\"mint\":\"").append(mint).append('"');
        }
        return json.append('}').toString();
    }

    private static String payload(String type, String path, int instructionIndex, String mint,
                                  SolTokenBalanceParser.TokenDelta delta) {
        String base = payload(type, path, instructionIndex, mint);
        return base.substring(0, base.length() - 1)
                + ",\"accountIndex\":" + delta.accountIndex()
                + ",\"before\":\"" + delta.before() + "\""
                + ",\"after\":\"" + delta.after() + "\"}";
    }

    // ------------------------------------------------------------ helpers

    /** @return null 表示该 slot 被跳过；数据暂不可用时抛异常由扫描器重试 */
    private JsonNode getBlock(long height) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("encoding", "jsonParsed");
        config.put("transactionDetails", "full");
        config.put("rewards", false);
        config.put("commitment", "finalized");
        // 不声明支持版本时，包含 V0 交易（含 ALT）的区块会被节点整体拒绝
        config.put("maxSupportedTransactionVersion", 0);
        try {
            JsonNode result = transport.call("getBlock", List.of(height, config));
            return result == null || result.isNull() || result.isMissingNode() ? null : result;
        } catch (JsonRpcException e) {
            if (isSkippedSlot(e)) {
                return null;
            }
            throw new CustodyException("SOL_BLOCK_UNAVAILABLE",
                    "Solana 区块数据暂不可用 slot=" + height + ": " + e.getMessage());
        }
    }

    /** 只有明确表示 slot 被跳过时才算空块；-32004（区块不可用）不在此列 */
    private static boolean isSkippedSlot(JsonRpcException e) {
        int code = e.code();
        if (code == SLOT_SKIPPED || code == SLOT_MISSING) {
            return true;
        }
        String message = e.getMessage();
        return message != null && message.contains("skipped");
    }
}