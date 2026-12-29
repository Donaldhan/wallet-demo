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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Solana JSON-RPC 节点实现。
 *
 * 方法映射：
 *   广播        sendTransaction(base64)
 *   确认数      getSignatureStatuses + getBlockHeight（finalized）
 *   余额        getBalance（原生）/ getTokenAccountsByOwner（SPL）
 *   扫描        getBlock(jsonParsed)
 *
 * 高度口径：本实现统一使用 slot 作为「区块高度」。
 * 原因是 getBlock 只接受 slot，而 getBlockHeight 与 slot 并不同步；
 * 若扫描游标用 blockHeight、取块用 slot，会导致游标与事件高度错位。
 *
 * 已跳过 slot（Solana 正常现象）由 blockHash 返回 "skipped:<slot>"、
 * scanBlock 返回空列表来表达，扫描游标可以正常前进。
 */
public final class SolanaJsonRpcNode implements ChainNode {

    private static final String CHAIN_CODE = Chain.SOL.code();
    /** getBlock 遇到被跳过 / 已裁剪的 slot */
    private static final int SLOT_SKIPPED = -32007;
    private static final int SLOT_MISSING = -32009;
    private static final int SLOT_NOT_AVAILABLE = -32004;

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
        JsonNode confirmations = status.path("confirmations");
        int confirmed;
        if (confirmations.isNumber()) {
            confirmed = confirmations.asInt();
        } else if ("finalized".equals(status.path("confirmationStatus").asText())) {
            // finalized 交易的 confirmations 为 null，用「当前高度 - 落块 slot + 1」归一化
            confirmed = (int) Math.max(1, latestHeight() - slot + 1);
        } else {
            confirmed = 0;
        }
        boolean reverted = !status.path("err").isNull() && !status.path("err").isMissingNode();
        return new ChainRpc.TxStatus(txHash, true, confirmed, null, slot, reverted);
    }

    @Override
    public long latestHeight() {
        JsonNode result = transport.call("getSlot", List.of(Map.of("commitment", "finalized")));
        return result.asLong();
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

    @Override
    public BigInteger balance(String address, String contractAddress) {
        if (contractAddress == null || contractAddress.isBlank()) {
            JsonNode result = transport.call("getBalance",
                    List.of(address, Map.of("commitment", "confirmed")));
            return result.path("value").bigIntegerValue();
        }
        JsonNode result = transport.call("getTokenAccountsByOwner", List.of(address,
                Map.of("mint", contractAddress),
                Map.of("encoding", "jsonParsed", "commitment", "confirmed")));
        BigInteger total = BigInteger.ZERO;
        for (JsonNode account : result.path("value")) {
            JsonNode amount = account.path("account").path("data").path("parsed")
                    .path("info").path("tokenAmount").path("amount");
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
            JsonNode transaction = entry.path("transaction");
            JsonNode signatures = transaction.path("signatures");
            if (!signatures.isArray() || signatures.isEmpty()) {
                continue;
            }
            String txHash = signatures.get(0).asText();
            int index = 0;

            // 原生 SOL：system transfer 指令即可还原来源/去向
            for (JsonNode instruction : transaction.path("message").path("instructions")) {
                if (!"system".equals(instruction.path("program").asText())
                        || !"transfer".equals(instruction.path("parsed").path("type").asText())) {
                    continue;
                }
                JsonNode info = instruction.path("parsed").path("info");
                JsonNode lamports = info.path("lamports");
                String destination = info.path("destination").asText(null);
                if (destination == null || !lamports.isNumber()
                        || lamports.bigIntegerValue().signum() <= 0) {
                    continue;
                }
                events.add(new ChainScanner.RawChainEvent(CHAIN_CODE, txHash, index++,
                        info.path("source").asText(null), destination, CHAIN_CODE, null,
                        lamports.bigIntegerValue(), height, blockHash,
                        "{\"type\":\"system.transfer\"}"));
            }

            // SPL Token：指令里的地址是 token account，必须用 pre/postTokenBalances 还原 owner 维度
            List<TokenDelta> deltas = tokenDeltas(entry.path("meta"));
            for (TokenDelta delta : deltas) {
                if (delta.change().signum() <= 0) {
                    continue;
                }
                events.add(new ChainScanner.RawChainEvent(CHAIN_CODE, txHash, index++,
                        senderOf(delta, deltas), delta.owner(),
                        assets.assetOf(delta.mint(), CHAIN_CODE), delta.mint(), delta.change(),
                        height, blockHash, "{\"type\":\"spl-token.transfer\"}"));
            }
        }
        return events;
    }

    private record TokenDelta(String owner, String mint, BigInteger change) {
    }

    private static List<TokenDelta> tokenDeltas(JsonNode meta) {
        if (meta == null || meta.isMissingNode() || meta.isNull()) {
            return List.of();
        }
        Map<String, BigInteger> before = new HashMap<>();
        for (JsonNode balance : meta.path("preTokenBalances")) {
            before.put(key(balance), amount(balance));
        }
        List<TokenDelta> deltas = new ArrayList<>();
        for (JsonNode balance : meta.path("postTokenBalances")) {
            String owner = balance.path("owner").asText(null);
            String mint = balance.path("mint").asText(null);
            if (owner == null || mint == null) {
                continue;
            }
            BigInteger change = amount(balance).subtract(before.getOrDefault(key(balance), BigInteger.ZERO));
            if (change.signum() == 0) {
                continue;
            }
            deltas.add(new TokenDelta(owner, mint, change));
        }
        return deltas;
    }

    /** 同一 mint 下找金额相等、方向相反的账户作为付款方；找不到时来源留空 */
    private static String senderOf(TokenDelta incoming, List<TokenDelta> all) {
        for (TokenDelta candidate : all) {
            if (candidate.mint().equals(incoming.mint())
                    && candidate.change().signum() < 0
                    && candidate.change().negate().equals(incoming.change())) {
                return candidate.owner();
            }
        }
        return null;
    }

    private static String key(JsonNode balance) {
        return balance.path("accountIndex").asText() + "|" + balance.path("mint").asText();
    }

    private static BigInteger amount(JsonNode balance) {
        JsonNode value = balance.path("uiTokenAmount").path("amount");
        return value.asText().isBlank() ? BigInteger.ZERO : new BigInteger(value.asText());
    }

    // ------------------------------------------------------------ helpers

    /** @return null 表示该 slot 被跳过或已不在账本中 */
    private JsonNode getBlock(long height) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("encoding", "jsonParsed");
        config.put("transactionDetails", "full");
        config.put("rewards", false);
        config.put("commitment", "finalized");
        try {
            JsonNode result = transport.call("getBlock", List.of(height, config));
            return result == null || result.isNull() || result.isMissingNode() ? null : result;
        } catch (JsonRpcException e) {
            if (isSkippedSlot(e)) {
                return null;
            }
            throw e;
        }
    }

    private static boolean isSkippedSlot(JsonRpcException e) {
        int code = e.code();
        if (code == SLOT_SKIPPED || code == SLOT_MISSING || code == SLOT_NOT_AVAILABLE) {
            return true;
        }
        String message = e.getMessage();
        return message != null && message.contains("skipped");
    }
}