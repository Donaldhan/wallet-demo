package com.cex.custody.chains.rpc;

import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.Hashing;
import com.cex.custody.core.chain.ChainNode;
import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.core.chain.ChainScanner;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bitcoin Core 节点实现（只读 + 广播，不接管 Core 钱包）。
 *
 * 方法映射：
 *   广播            sendrawtransaction
 *   确认数/状态     getrawtransaction(verbose=true) + getblockheader(height)
 *   余额            scantxoutset（默认，无需钱包）/ listunspent（需钱包导入地址）
 *   扫描            getblock(verbosity=3，节点不支持时回退 2)
 *
 * BTC 是 UTXO 模型，扫描结果不是「转账」，而是 UTXO 事实：
 *   - 每个 vout 产生 UTXO_CREATE（outpoint = txid:vout，地址不可解析时保留 script 信息）
 *   - 每个 vin 产生 UTXO_SPEND（outpoint = 前序 txid:vout）
 *   - coinbase 交易不可花费、不构成充值，整笔跳过
 *
 * 金额一律按 8 位小数换算为 satoshi，使用 movePointRight(8).toBigIntegerExact()
 * 做精度断言：节点返回超过 8 位小数时直接抛错，绝不四舍五入，也不经过 double。
 */
public final class BitcoinCoreNode implements ChainNode {

    /** 不需要 Bitcoin Core 钱包，按 UTXO 集扫描地址余额 */
    public static final String BALANCE_SCAN = "scantxoutset";
    /** 需要 Core 钱包已导入该地址的 watch-only 信息 */
    public static final String BALANCE_LISTUNSPENT = "listunspent";

    /** Bitcoin Core: 交易不在内存池也不在链上 */
    private static final int RPC_INVALID_ADDRESS_OR_KEY = -5;

    private static final int BTC_DECIMALS = 8;
    private static final int VERBOSITY_WITH_PREVOUT = 3;
    private static final int VERBOSITY_BLOCK_TX = 2;

    private final JsonRpcTransport transport;
    private final String balanceSource;
    /** 节点是否支持 verbosity=3：一次失败后固定回退到 2，避免每次扫描都先失败一次 */
    private volatile boolean prevoutSupported = true;

    public BitcoinCoreNode(JsonRpcTransport transport) {
        this(transport, BALANCE_SCAN);
    }

    public BitcoinCoreNode(JsonRpcTransport transport, String balanceSource) {
        this.transport = transport;
        this.balanceSource = balanceSource == null ? BALANCE_SCAN : balanceSource.toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------ 广播与状态

    @Override
    public String broadcast(byte[] rawTx) {
        JsonNode result = transport.call("sendrawtransaction", List.of(Hashing.hex(rawTx)));
        String txHash = result.asText(null);
        if (txHash == null || txHash.isBlank()) {
            throw new CustodyException("BROADCAST_REJECTED", "节点未返回 txid");
        }
        return txHash;
    }

    @Override
    public int confirmations(String txHash) {
        ChainRpc.TxStatus status = status(txHash);
        return status.found() ? status.confirmations() : -1;
    }

    @Override
    public ChainRpc.TxStatus status(String txHash) {
        JsonNode tx;
        try {
            tx = transport.call("getrawtransaction", List.of(txHash, true));
        } catch (JsonRpcException e) {
            if (e.code() == RPC_INVALID_ADDRESS_OR_KEY) {
                // -5 既可能是「交易不存在」，也可能是「节点没开 txindex」，两者不能混为一谈
                if (notIndexed(e.getMessage())) {
                    throw new CustodyException("NODE_NOT_INDEXED",
                            "节点缺少交易索引，无法查询历史交易 " + txHash
                                    + "；请开启 txindex=1 或按 blockHash 查询");
                }
                return ChainRpc.TxStatus.notFound(txHash);
            }
            throw e;
        }
        if (tx == null || tx.isNull() || tx.isMissingNode()) {
            return ChainRpc.TxStatus.notFound(txHash);
        }
        // 未确认交易没有 confirmations / blockhash 字段，按 0 确认处理
        int confirmations = Math.max(0, tx.path("confirmations").asInt(0));
        String blockHash = textOrNull(tx.path("blockhash"));
        long height = 0;
        if (blockHash != null) {
            height = transport.call("getblockheader", List.of(blockHash, true)).path("height").asLong(0);
        }
        return new ChainRpc.TxStatus(txHash, true, confirmations, blockHash, height);
    }

    @Override
    public long latestHeight() {
        return transport.call("getblockcount").asLong();
    }

    @Override
    public String blockHash(long height) {
        JsonNode result = transport.call("getblockhash", List.of(height));
        String hash = result.asText(null);
        if (hash == null || hash.isBlank()) {
            throw new CustodyException("BLOCK_NOT_FOUND", "区块不存在: " + height);
        }
        return hash;
    }

    // ------------------------------------------------------------ 余额

    @Override
    public BigInteger balance(String address, String contractAddress) {
        if (contractAddress != null && !contractAddress.isBlank()) {
            throw new CustodyException("ASSET_UNSUPPORTED", "BTC 不支持合约代币: " + contractAddress);
        }
        if (BALANCE_LISTUNSPENT.equals(balanceSource)) {
            return listunspentBalance(address);
        }
        JsonNode result = transport.call("scantxoutset",
                List.of("start", List.of("addr(" + address + ")")));
        if (!result.path("success").asBoolean(false)) {
            throw new CustodyException("NODE_ERROR", "scantxoutset 未成功: " + address);
        }
        return toSatoshi(result.path("total_amount"));
    }

    private BigInteger listunspentBalance(String address) {
        JsonNode entries = transport.call("listunspent", List.of(0, 9_999_999, List.of(address)));
        BigInteger total = BigInteger.ZERO;
        for (JsonNode entry : entries) {
            total = total.add(toSatoshi(entry.path("amount")));
        }
        return total;
    }

    // ------------------------------------------------------------ 区块扫描

    @Override
    public List<ChainScanner.RawChainEvent> scanBlock(long height) {
        String hash = blockHash(height);
        JsonNode block = getBlock(hash);
        long blockHeight = block.path("height").asLong(height);
        String blockHash = block.path("hash").asText(hash);

        List<ChainScanner.RawChainEvent> events = new ArrayList<>();
        for (JsonNode tx : block.path("tx")) {
            if (isCoinbase(tx)) {
                // 挖矿产出不可花费，也不会是平台充值
                continue;
            }
            String txHash = tx.path("txid").asText(null);
            if (txHash == null) {
                continue;
            }
            events.addAll(parseOutputs(txHash, tx, blockHeight, blockHash));
            events.addAll(parseInputs(txHash, tx, blockHeight, blockHash));
        }
        return events;
    }

    /** 每个 vout 一条 CREATE 事实；地址无法解析时仍保留金额与脚本类型 */
    private static List<ChainScanner.RawChainEvent> parseOutputs(String txHash, JsonNode tx,
                                                                 long blockHeight, String blockHash) {
        List<ChainScanner.RawChainEvent> events = new ArrayList<>();
        int position = 0;
        for (JsonNode vout : tx.path("vout")) {
            JsonNode script = vout.path("scriptPubKey");
            int voutIndex = vout.path("n").asInt(position);
            position++;
            BigInteger amount = toSatoshi(vout.path("value"));
            if (amount.signum() <= 0) {
                continue;
            }
            String payload = "{\"vout\":" + voutIndex
                    + ",\"type\":\"" + script.path("type").asText("unknown") + "\"}";
            events.add(new ChainScanner.RawChainEvent(Chain.BTC.code(), txHash, voutIndex,
                    null, addressOf(script), Chain.BTC.code(), null, amount, blockHeight, blockHash,
                    payload, ChainScanner.EventType.UTXO_CREATE, txHash + ":" + voutIndex));
        }
        return events;
    }

    /**
     * 每个 vin 一条 SPEND 事实。消费方地址与金额来自 prevout；
     * 节点不支持 verbosity=3（或区块被裁剪）时 prevout 缺失，
     * 此时仍以 vin 中的 txid/vout 记录 outpoint，金额记 0、地址留空。
     */
    private static List<ChainScanner.RawChainEvent> parseInputs(String txHash, JsonNode tx,
                                                                long blockHeight, String blockHash) {
        List<ChainScanner.RawChainEvent> events = new ArrayList<>();
        int position = 0;
        for (JsonNode vin : tx.path("vin")) {
            String prevTxid = textOrNull(vin.path("txid"));
            int prevVout = vin.path("vout").asInt(-1);
            if (prevTxid == null || prevVout < 0) {
                continue;
            }
            JsonNode prevout = vin.path("prevout");
            boolean hasPrevout = prevout.isObject();
            JsonNode script = prevout.path("scriptPubKey");
            BigInteger amount = toSatoshi(prevout.path("value"));
            String payload = "{\"vin\":" + position + ",\"prevout\":" + hasPrevout + "}";
            events.add(new ChainScanner.RawChainEvent(Chain.BTC.code(), txHash,
                    ChainScanner.SPEND_EVENT_INDEX_OFFSET + position,
                    addressOf(script), null, Chain.BTC.code(), null, amount,
                    blockHeight, blockHash, payload, ChainScanner.EventType.UTXO_SPEND,
                    prevTxid + ":" + prevVout));
            position++;
        }
        return events;
    }

    private JsonNode getBlock(String hash) {
        if (prevoutSupported) {
            try {
                return transport.call("getblock", List.of(hash, VERBOSITY_WITH_PREVOUT));
            } catch (JsonRpcException e) {
                // 老版本 Core 不认识 verbosity=3：固定回退，后续扫描不再重试
                prevoutSupported = false;
            }
        }
        return transport.call("getblock", List.of(hash, VERBOSITY_BLOCK_TX));
    }

    private static boolean isCoinbase(JsonNode tx) {
        JsonNode inputs = tx.path("vin");
        return inputs.isArray() && !inputs.isEmpty() && inputs.get(0).has("coinbase");
    }

    /**
     * 兼容 Bitcoin Core 不同版本的返回结构：
     * 新版为 scriptPubKey.address，老版为 scriptPubKey.addresses 数组。
     * 多签 / 非标准脚本可能没有地址表示，此时返回 null，调用方不得丢弃该输出。
     */
    private static String addressOf(JsonNode script) {
        String address = textOrNull(script.path("address"));
        if (address != null) {
            return address;
        }
        JsonNode addresses = script.path("addresses");
        if (addresses.isArray() && !addresses.isEmpty()) {
            return addresses.get(0).asText(null);
        }
        return null;
    }

    /** 节点金额（BTC，最多 8 位小数）-> satoshi；不经过 double，精度溢出直接失败 */
    private static BigInteger toSatoshi(JsonNode amount) {
        if (amount == null || amount.isNull() || amount.isMissingNode()
                || amount.isObject() || amount.isArray()) {
            return BigInteger.ZERO;
        }
        BigDecimal value;
        try {
            value = amount.isBigDecimal() ? amount.decimalValue() : new BigDecimal(amount.asText());
        } catch (NumberFormatException e) {
            throw new CustodyException("AMOUNT_INVALID", "节点返回非法 BTC 金额: " + amount);
        }
        if (value.signum() < 0) {
            throw new CustodyException("AMOUNT_INVALID", "节点返回负数金额: " + value);
        }
        try {
            return value.movePointRight(BTC_DECIMALS).toBigIntegerExact();
        } catch (ArithmeticException e) {
            throw new CustodyException("AMOUNT_PRECISION", "BTC 金额超过 8 位小数: " + value);
        }
    }

    private static boolean notIndexed(String message) {
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("txindex") || lower.contains("block hash") || lower.contains("blockhash");
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || node.asText().isBlank()) {
            return null;
        }
        return node.asText();
    }
}