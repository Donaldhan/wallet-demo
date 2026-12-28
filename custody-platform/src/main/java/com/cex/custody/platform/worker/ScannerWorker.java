package com.cex.custody.platform.worker;

import com.cex.custody.core.Chain;
import com.cex.custody.core.chain.ChainScanner;
import com.cex.custody.platform.node.ChainNode;
import com.cex.custody.platform.repository.WalletRepository;
import com.cex.custody.platform.service.DepositService;

import java.util.Map;
import java.util.function.Consumer;

/**
 * 区块扫描进程。
 *
 * 一次 runOnce 的语义：
 *   1. 从 chain_scan_checkpoint 之后逐块扫描，写入 deposit_event
 *   2. 游标只能前进，重复执行天然幂等
 *   3. 每轮结束后统一刷新确认数，达标即入账
 */
public final class ScannerWorker {

    private final Map<Chain, ? extends ChainNode> nodes;
    private final DepositService depositService;
    private final WalletRepository wallets;
    private final Consumer<String> log;

    public ScannerWorker(Map<Chain, ? extends ChainNode> nodes, DepositService depositService,
                         WalletRepository wallets, Consumer<String> log) {
        this.nodes = nodes;
        this.depositService = depositService;
        this.wallets = wallets;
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
                    .map(cp -> cp.lastHeight())
                    .orElse(0L);

            while (cursor < chainHeight) {
                long next = cursor + 1;
                String blockHash = node.blockHash(next);
                for (ChainScanner.RawChainEvent event : node.scanBlock(next)) {
                    if (depositService.ingest(event)) {
                        newEvents++;
                    }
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
}