package com.cex.custody.chains.rpc;

import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.ChainNode;
import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.core.chain.ChainScanner;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameter;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.Request;
import org.web3j.protocol.core.Response;
import org.web3j.protocol.core.methods.request.EthFilter;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthBlock;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.protocol.core.methods.response.EthLog;
import org.web3j.protocol.core.methods.response.EthSendTransaction;
import org.web3j.protocol.core.methods.response.Log;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.utils.Numeric;

import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * EVM 节点实现，使用 web3j typed API（不做手写 JSON 拼接）。
 *
 * 语义约定：
 *   - receipt 尚未生成 = 已进内存池但 0 确认（found=true），不是「节点不认识」
 *   - receipt.status = 0x0 = 已上链但执行失败，用 reverted 标记，业务层不得计为成功
 *   - ERC20 收款从 Transfer 事件日志解析，assetCode 由 chain_asset 配置映射
 */
public final class EvmJsonRpcNode implements ChainNode {

    /** keccak256("Transfer(address,address,uint256)") */
    static final String TRANSFER_TOPIC =
            "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef";
    /** balanceOf(address) 选择器 */
    private static final String BALANCE_OF_SELECTOR = "0x70a08231";

    private final Web3j web3j;
    private final TokenAssets assets;
    private final String chainCode = Chain.ETH.code();

    public EvmJsonRpcNode(Web3j web3j) {
        this(web3j, TokenAssets.empty());
    }

    public EvmJsonRpcNode(Web3j web3j, TokenAssets assets) {
        this.web3j = web3j;
        this.assets = assets == null ? TokenAssets.empty() : assets;
    }

    // ------------------------------------------------------------ 广播与状态

    @Override
    public String broadcast(byte[] rawTx) {
        EthSendTransaction response = send(web3j.ethSendRawTransaction(Numeric.toHexString(rawTx)));
        String txHash = response.getTransactionHash();
        if (txHash == null || txHash.isBlank()) {
            throw new CustodyException("BROADCAST_REJECTED", "节点未返回交易哈希");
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
        TransactionReceipt receipt = send(web3j.ethGetTransactionReceipt(txHash))
                .getTransactionReceipt().orElse(null);
        if (receipt == null) {
            // 已提交但尚未出块：0 确认，不能判定为「节点不认识」
            return new ChainRpc.TxStatus(txHash, true, 0, null, 0);
        }
        long blockNumber = receipt.getBlockNumber() == null ? 0 : receipt.getBlockNumber().longValue();
        int confirmations = blockNumber == 0 ? 0
                : (int) Math.max(1, latestHeight() - blockNumber + 1);
        boolean reverted = "0x0".equalsIgnoreCase(receipt.getStatus());
        return new ChainRpc.TxStatus(txHash, true, confirmations, receipt.getBlockHash(),
                blockNumber, reverted);
    }

    @Override
    public long latestHeight() {
        return send(web3j.ethBlockNumber()).getBlockNumber().longValue();
    }

    @Override
    public String blockHash(long height) {
        EthBlock.Block block = send(web3j.ethGetBlockByNumber(blockParameter(height), false)).getBlock();
        if (block == null) {
            throw new CustodyException("BLOCK_NOT_FOUND", "区块不存在: " + height);
        }
        return block.getHash();
    }

    // ------------------------------------------------------------ 余额

    @Override
    public BigInteger balance(String address, String contractAddress) {
        if (contractAddress == null || contractAddress.isBlank()) {
            return send(web3j.ethGetBalance(address, DefaultBlockParameterName.LATEST)).getBalance();
        }
        String data = BALANCE_OF_SELECTOR + padAddress(address);
        EthCall call = send(web3j.ethCall(
                Transaction.createEthCallTransaction(address, contractAddress, data),
                DefaultBlockParameterName.LATEST));
        if (call.isReverted()) {
            throw new CustodyException("NODE_ERROR", "balanceOf 调用被回滚: " + contractAddress);
        }
        String value = call.getValue();
        if (value == null || value.isBlank() || "0x".equals(value)) {
            return BigInteger.ZERO;
        }
        return Numeric.toBigInt(value);
    }

    // ------------------------------------------------------------ 区块扫描

    @Override
    public List<ChainScanner.RawChainEvent> scanBlock(long height) {
        EthBlock.Block block = send(web3j.ethGetBlockByNumber(blockParameter(height), true)).getBlock();
        if (block == null) {
            return List.of();
        }
        long blockNumber = block.getNumber().longValue();
        String blockHash = block.getHash();
        List<ChainScanner.RawChainEvent> events = new ArrayList<>();
        int index = 0;

        // 原生币：交易 value > 0 且存在接收方
        for (EthBlock.TransactionResult<?> result : block.getTransactions()) {
            if (!(result.get() instanceof EthBlock.TransactionObject tx) || tx.getTo() == null) {
                continue;
            }
            BigInteger value = tx.getValue() == null ? BigInteger.ZERO : tx.getValue();
            if (value.signum() <= 0) {
                continue;
            }
            events.add(new ChainScanner.RawChainEvent(chainCode, tx.getHash(), index++,
                    tx.getFrom(), tx.getTo(), chainCode, null, value, blockNumber, blockHash,
                    "{\"type\":\"native\"}"));
        }

        // ERC20：只取本块 Transfer 日志
        for (ChainScanner.RawChainEvent event : erc20Transfers(height, blockNumber, blockHash)) {
            events.add(new ChainScanner.RawChainEvent(event.chainCode(), event.txHash(), index++,
                    event.fromAddress(), event.toAddress(), event.assetCode(), event.contractAddress(),
                    event.amount(), event.blockHeight(), event.blockHash(), event.rawPayload()));
        }
        return events;
    }

    private List<ChainScanner.RawChainEvent> erc20Transfers(long height, long blockNumber, String blockHash) {
        List<String> contracts = assets.contracts().stream()
                .filter(EvmJsonRpcNode::isEvmAddress)
                .toList();
        if (contracts.isEmpty()) {
            // 未配置任何 Token 合约时不做全量日志扫描：既避免无效请求，也避免把未知 Token 计成资产
            return List.of();
        }
        EthFilter filter = new EthFilter(blockParameter(height), blockParameter(height), contracts);
        filter.addSingleTopic(TRANSFER_TOPIC);
        List<ChainScanner.RawChainEvent> events = new ArrayList<>();
        for (EthLog.LogResult<?> result : send(web3j.ethGetLogs(filter)).getLogs()) {
            if (!(result.get() instanceof Log log) || log.getTopics().size() < 3) {
                continue;
            }
            String contract = log.getAddress();
            String from = topicToAddress(log.getTopics().get(1));
            String to = topicToAddress(log.getTopics().get(2));
            String data = log.getData();
            if (from == null || to == null || data == null || data.isBlank() || "0x".equals(data)) {
                continue;
            }
            events.add(new ChainScanner.RawChainEvent(chainCode, log.getTransactionHash(), 0, from, to,
                    assets.assetOf(contract, chainCode), contract, Numeric.toBigInt(data), blockNumber,
                    blockHash, "{\"type\":\"erc20.transfer\"}"));
        }
        return events;
    }

    // ------------------------------------------------------------ helpers

    private static DefaultBlockParameter blockParameter(long height) {
        return DefaultBlockParameter.valueOf(BigInteger.valueOf(height));
    }

    /** 左补零到 32 字节，address 允许带或不带 0x */
    private static String padAddress(String address) {
        String hex = Numeric.cleanHexPrefix(address).toLowerCase();
        return "0".repeat(64 - hex.length()) + hex;
    }

    private static boolean isEvmAddress(String value) {
        return value != null && value.matches("0[xX][0-9a-fA-F]{40}");
    }

    /** topic 是 32 字节左补零地址，取低 20 字节 */
    private static String topicToAddress(String topic) {
        if (topic == null) {
            return null;
        }
        String hex = Numeric.cleanHexPrefix(topic);
        if (hex.length() < 40) {
            return null;
        }
        return "0x" + hex.substring(hex.length() - 40);
    }

    private static <T extends Response<?>> T send(Request<?, T> request) {
        try {
            T response = request.send();
            Response.Error error = response.getError();
            if (error != null) {
                throw new JsonRpcException(error.getCode(), error.getMessage(), null);
            }
            return response;
        } catch (IOException e) {
            throw new CustodyException("RPC_UNAVAILABLE", "EVM 节点不可用: " + e.getMessage());
        }
    }
}