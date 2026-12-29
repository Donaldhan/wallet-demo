package com.cex.custody.platform.worker;

import com.cex.custody.core.Chain;
import com.cex.custody.core.chain.ChainNode;
import com.cex.custody.core.chain.ChainScanner;
import com.cex.custody.platform.PlatformConfig;
import com.cex.custody.platform.domain.ChainResource;
import com.cex.custody.platform.repository.WalletRepository;
import com.cex.custody.platform.service.DepositService;

import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 区块扫描进程。
 *
 * 一次 runOnce 的语义：
 *   1. 先做重组检测：游标区块的哈希与链上不一致时回退重扫
 *   2. 从 chain_scan_checkpoint 之后逐块扫描，写入 deposit_event
 *   3. BTC 的 UTXO 事实同步写穿 wallet_utxo 台账（CREATE 入库、SPEND 标记已花费）
 *   4. 游标只能前进，重复执行天然幂等
 *   5. 每轮结束后统一刷新确认数，达标即入账
 *
 * 重组处理策略：只保存了最新区块哈希，无法精确定位分叉点，因此回退 reorgDepth 个区块重扫；
 * 未入账订单置 ORPHANED，已入账订单转 NEEDS_RECONCILIATION（账本不自动冲正）。
 */
public final class ScannerWorker {

    private final Map<Chain, ? extends ChainNode> nodes;
    private final DepositService depositService;
    private final WalletRepository wallets;
    private final PlatformConfig config;
    private final Consumer<String> log;

    public ScannerWorker(Map<Chain, ? extends ChainNode> nodes, DepositService depositService,
                         WalletRepository wallets, PlatformConfig config, Consumer<String> log) {
        this.nodes = nodes;
        this.depositService = depositService;
        this.wallets = wallets;
        this.config = config;
        this.log = log;
    }

    public int runOnce() {
        int scannedBlocks = 0;
        int newEvents = 0;
        for (Map.Entry<Chain, ? extends ChainNode> entry : nodes.entrySet()) {
            Chain chain = entry.getKey();
            ChainNode node = entry.getValue();
            long chainHeight = node.latestHeight();
            long cursor = wallets.checkpoint(chain.code())
                    .map(ChainResource.ScanCheckpoint::lastHeight)
                    .orElse(0L);

            long rewound = rollbackIfReorged(chain, node, cursor);
            if (rewound >= 0) {
                cursor = rewound;
                chainHeight = node.latestHeight();
            }

            while (cursor < chainHeight) {
                long next = cursor + 1;
                String blockHash = node.blockHash(next);
                for (ChainScanner.RawChainEvent event : node.scanBlock(next)) {
                    if (depositService.ingest(event)) {
                        newEvents++;
                    }
                    syncUtxo(chain, event, chainHeight);
                }
                wallets.advanceCheckpoint(chain.code(), next, blockHash);
                cursor = next;
                scannedBlocks++;
            }

            int credited = depositService.refresh(chain.code(), chainHeight);
            if (credited > 0) {
                log.accept("[scanner] " + chain.code() + " 入账 " + credited + " 笔充值");
            }
        }
        if (scannedBlocks > 0) {
            log.accept("[scanner] 扫描 " + scannedBlocks + " 个区块，新增事件 " + newEvents + " 条");
        }
        return scannedBlocks;
    }

    /**
     * 校验游标区块是否仍在主链上。
     *
     * @return 回退后的游标；未发生重组时返回 -1
     */
    private long rollbackIfReorged(Chain chain, ChainNode node, long cursor) {
        if (cursor <= 0) {
            return -1;
        }
        Optional<ChainResource.ScanCheckpoint> checkpoint = wallets.checkpoint(chain.code());
        if (checkpoint.isEmpty() || checkpoint.get().lastBlockHash() == null) {
            return -1;
        }
        String onChainHash = node.blockHash(cursor);
        if (checkpoint.get().lastBlockHash().equals(onChainHash)) {
            return -1;
        }

        long from = Math.max(1, cursor - config.reorgDepth() + 1);
        int affectedOrders = depositService.rollback(chain.code(), from);
        int removedUtxos = wallets.rollbackUtxos(from);
        wallets.rewindCheckpoint(chain.code(), from - 1);
        log.accept("[scanner] " + chain.code() + " 检测到重组：高度 " + cursor + " 的区块哈希由 "
                + checkpoint.get().lastBlockHash() + " 变为 " + onChainHash
                + "，回退到 " + (from - 1) + " 重扫 " + (cursor - from + 1)
                + " 个区块；失效订单 " + affectedOrders + " 笔，作废 UTXO " + removedUtxos + " 个");
        return from - 1;
    }

    /** BTC UTXO 事实写穿台账；非平台地址不入库，避免台账被全网数据撑爆 */
    private void syncUtxo(Chain chain, ChainScanner.RawChainEvent event, long chainHeight) {
        if (event.utxoCreate()) {
            if (event.toAddress() == null
                    || wallets.byAddress(chain, event.toAddress()).isEmpty()) {
                return;
            }
            Outpoint outpoint = Outpoint.parse(event.outpoint());
            if (outpoint == null) {
                return;
            }
            int confirmations = (int) Math.max(1, chainHeight - event.blockHeight() + 1);
            wallets.addUtxo(new ChainResource.Utxo(outpoint.txid(), outpoint.vout(),
                    event.toAddress(), event.assetCode(), event.amount(), confirmations,
                    "AVAILABLE", null, event.blockHeight()));
            return;
        }
        if (!event.utxoSpend()) {
            return;
        }
        Outpoint outpoint = Outpoint.parse(event.outpoint());
        if (outpoint == null) {
            return;
        }
        wallets.utxo(outpoint.txid(), outpoint.vout()).ifPresent(utxo -> {
            if ("LOCKED".equals(utxo.status())) {
                // 正在签名的 UTXO 被链上提前花费：不改状态，留给人工核对
                log.accept("[scanner] UTXO " + outpoint + " 已被链上花费但仍为 LOCKED，需人工核对");
                return;
            }
            wallets.markUtxoSpent(outpoint.txid(), outpoint.vout());
        });
    }

    private record Outpoint(String txid, int vout) {

        static Outpoint parse(String value) {
            if (value == null) {
                return null;
            }
            int separator = value.lastIndexOf(':');
            if (separator <= 0) {
                return null;
            }
            try {
                return new Outpoint(value.substring(0, separator),
                        Integer.parseInt(value.substring(separator + 1)));
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}