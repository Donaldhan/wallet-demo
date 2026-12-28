package com.cex.custody.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 托管平台启动入口。进程角色由 custody.role 决定：
 *   scanner | broadcaster | outbox | demo | api
 * 每个角色只拉起自己的循环，进程之间通过仓储（生产为数据库）协作。
 */
@SpringBootApplication
public class CustodyApplication {

    public static void main(String[] args) {
        SpringApplication.run(CustodyApplication.class, args);
    }
}