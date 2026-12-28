package com.cex.custody.core;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 业务号生成器：时间有序 + 进程内自增 + 随机后缀，便于按时间检索且避免碰撞。
 * 生产环境可替换为雪花算法（同一接口）。
 */
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final AtomicLong SEQ = new AtomicLong();
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private Ids() {
    }

    public static synchronized String next(String prefix) {
        long seq = SEQ.incrementAndGet() % 10000;
        int suffix = RANDOM.nextInt(9000) + 1000;
        return prefix + "-" + TS.format(LocalDateTime.now()) + "-" + String.format("%04d%04d", seq, suffix);
    }

    public static String event(String prefix) {
        return next(prefix);
    }
}