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

/**
 * Bitcoin Core 节点实现（只读 + 广播，不接管 Core 钱包）。
 *
 * 方法映射：
 *   广播            sendrawtransaction
 *   确认数/状态     getrawtransaction(verbose=true) + getblockheader(height)
 *   余额            scantxoutset（默认，无需钱包）/ listunspent（需钱包导入地址）
 *   扫描            getblock(verbosity=2)
 *
 * 金额一律按 8 位小数换算为 satoshi，使用 movePointRight(8).toBigIntegerExact()
 * 做精度断言：节点返回超过 8 位小数时直接抛错，绝不四舍五入。
 */
public final class BitcoinCoreNode implements ChainNode {

    /** 不需要 Bitcoin Core 钱包，按 UTXO 集扫描地址余额 */
    public static final String BALANCE_SCAN = "scantxoutset";
    /** 需要 Core 钱包已导入该地址的 watch-only 信息 */
    public static final String BALANCE_LISTUNSPENT = "listunspent";

    /** Bitcoin Core: 交易不在内存池也不在链上 */
    private static final int RPC_INVALID_ADDRESS_OR_KEY = -5;

    private static final int BTC_DECIMALS = 8;

    private final JsonRpcTransport transport;
    private final String balanceSource;

    public BitcoinCoreNode(JsonRpcTransport transport) {
        this(transport, BALANCE_SCAN);
    }

    public BitcoinCoreNode(JsonRpcTransport transport, String balanceSource) {
        this.transport = transport;
        this.balanceSource = balanceSource == null ? BALANCE_SCAN : balanceSource.toLowerCase();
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
        JsonNode block = transport.call("getblock", List.of(hash, 2));
        long blockHeight = block.path("height").asLong(height);
        String blockHash = block.path("hash").asText(hash);

        List<ChainScanner.RawChainEvent> events = new ArrayList<>();
        for (JsonNode tx : block.path("tx")) {
            String txHash = tx.path("txid").asText(null);
            if (txHash == null) {
                continue;
            }
            String from = firstInputAddress(tx);
            int index = 0;
            for (JsonNode vout : tx.path("vout")) {
                JsonNode script = vout.path("scriptPubKey");
                String to = addressOf(script);
                if (to == null) {
                    index++;
                    continue;
                }
                BigInteger amount = toSatoshi(vout.path("value"));
                if (amount.signum() <= 0) {
                    index++;
                    continue;
                }
                String payload = "{\"vout\":" + vout.path("n").asInt(index)
                        + ",\"type\":\"" + script.path("type").asText("unknown") + "\"}";
                events.add(new ChainScanner.RawChainEvent(Chain.BTC.code(), txHash, index, from, to,
                        Chain.BTC.code(), null, amount, blockHeight, blockHash, payload));
                index++;
            }
        }
        return events;
    }

    private static String firstInputAddress(JsonNode tx) {
        for (JsonNode vin : tx.path("vin")) {
            // coinbase 输入没有 prevout，来源地址留空
            JsonNode script = vin.path("prevout").path("scriptPubKey");
            String address = addressOf(script);
            if (address != null) {
                return address;
            }
        }
        return null;
    }

    /**
     * 兼容 Bitcoin Core 不同版本的返回结构：
     * 新版为 scriptPubKey.address，老版为 scriptPubKey.addresses 数组。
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

    /** 节点金额（BTC，最多 8 位小数）-> satoshi；精度溢出直接失败 */
    private static BigInteger toSatoshi(JsonNode amount) {
        if (amount == null || amount.isNull() || amount.isMissingNode()) {
            return BigInteger.ZERO;
        }
        BigDecimal value;
        if (amount.isBigDecimal()) {
            value = amount.decimalValue();
        } else if (amount.isNumber()) {
            value = BigDecimal.valueOf(amount.asDouble());
        } else {
            value = new BigDecimal(amount.asText());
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

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || node.asText().isBlank()) {
            return null;
        }
        return node.asText();
    }
}