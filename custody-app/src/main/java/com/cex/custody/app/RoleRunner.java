package com.cex.custody.app;

import com.cex.custody.core.Chain;
import com.cex.custody.core.StateMachines;
import com.cex.custody.platform.CustodyEngine;
import com.cex.custody.platform.domain.Consolidation;
import com.cex.custody.platform.domain.Deposit;
import com.cex.custody.platform.domain.Wallet;
import com.cex.custody.platform.domain.Withdrawal;
import com.cex.custody.platform.service.LedgerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.math.BigInteger;

/**
 * 按角色拉起进程。
 *
 *  scanner      区块扫描器：逐块扫描 -> 写事件 -> 推进确认数 -> 入账
 *  broadcaster  广播器：提交交易 -> 轮询确认数 -> 通知业务完成
 *  outbox       Outbox 投递：事务性事件异步外发
 *  demo         本地演示：三个进程按节奏驱动，跑通充值 -> 归集 -> 提币
 *  api          待命（保留给外部 API/运维入口）
 */
@Component
public class RoleRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RoleRunner.class);

    private final CustodyEngine engine;
    private final String role;
    private final long intervalMillis;

    public RoleRunner(CustodyEngine engine,
                      @Value("${custody.role:api}") String role,
                      @Value("${custody.interval-ms:2000}") long intervalMillis) {
        this.engine = engine;
        this.role = role;
        this.intervalMillis = intervalMillis;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        log.info("托管平台以角色 [{}] 启动", role);
        switch (role) {
            case "scanner" -> loop("扫描器", engine::scanOnce);
            case "broadcaster" -> loop("广播器", engine::broadcastOnce);
            case "outbox" -> loop("Outbox", engine::publishOutboxOnce);
            case "demo" -> runDemo();
            default -> log.info("api 角色待命，未启动后台循环");
        }
    }

    private void loop(String name, java.util.function.IntSupplier task) throws InterruptedException {
        while (!Thread.currentThread().isInterrupted()) {
            int actions = task.getAsInt();
            if (actions > 0) {
                log.info("[{}] 本轮完成 {} 个动作", name, actions);
            }
            Thread.sleep(intervalMillis);
        }
    }

    // ------------------------------------------------------------ 演示链路

    private void runDemo() throws InterruptedException {
        String userId = "U1001";
        BigInteger depositAmount = new BigInteger("5000000000000000000");
        BigInteger oneEth = new BigInteger("1000000000000000000");
        BigInteger fee = new BigInteger("10000000000000000");

        Wallet hot = engine.createPlatformWallet(Chain.ETH, "DOM-HOT", "W-HOT-ETH");
        Wallet deposit = engine.createDepositAddress(Chain.ETH, userId);
        log.info("充值地址 {}  热钱包 {}", deposit.address(), hot.address());

        engine.submitDeposit(Chain.ETH, "0x" + "aa".repeat(20), deposit.address(), "ETH", null, depositAmount);
        advance(1);
        advance(1);
        advance(1);
        Deposit.Order credited = engine.depositRepository().allOrders().get(0);
        log.info("充值订单 {} 状态 {} 金额 {}", credited.depositNo(), credited.status(), credited.amount());

        Consolidation consolidation = engine.consolidate(Chain.ETH, "ETH", deposit.walletId(),
                hot.walletId(), oneEth.multiply(BigInteger.valueOf(2)), fee);
        advance(3);
        log.info("归集订单 {} 状态 {}", consolidation.consolidationNo(),
                engine.consolidations().require(consolidation.consolidationNo()).status());

        String toAddress = "0x" + "bb".repeat(20);
        engine.policy().allowAddress(toAddress);
        Withdrawal withdrawal = engine.withdraw("DEMO-CR-1", userId, Chain.ETH, "ETH",
                hot.walletId(), toAddress, oneEth, fee);
        advance(3);
        Withdrawal done = engine.withdrawals().require(withdrawal.withdrawalNo());
        log.info("提币订单 {} 状态 {}", done.withdrawalNo(), done.status());

        log.info("用户可用余额 {} wei", engine.ledger().balance(LedgerService.userAvailable(userId, "ETH")));
        log.info("手续费收入 {} wei", engine.ledger().balance(LedgerService.feeIncome("ETH")));
        log.info("热钱包余额 {} wei", engine.ledger().balance(
                LedgerService.platformWallet(hot.walletId(), "ETH")));
        log.info("Outbox 事件 {} 条，已投递 {} 条",
                engine.outboxRepository().all().size(),
                engine.outboxRepository().all().stream().filter(e -> e.published()).count());
        log.info("演示结束：充值={}, 归集={}, 提币={}",
                credited.status(),
                engine.consolidations().require(consolidation.consolidationNo()).status(),
                done.status());
    }

    /** 一轮「广播 + 出块 + 扫描 + 投递」，模拟真实链上节奏 */
    private void advance(int rounds) throws InterruptedException {
        for (int i = 0; i < rounds; i++) {
            // 一轮完整节奏：提交待广播交易 -> 出块 -> 扫描充值 -> 轮询确认数 -> 投递事件
            engine.broadcastOnce();
            engine.mine(Chain.ETH);
            engine.scanOnce();
            engine.broadcastOnce();
            engine.publishOutboxOnce();
            Thread.sleep(50);
        }
    }
}