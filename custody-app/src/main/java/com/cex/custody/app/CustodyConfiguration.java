package com.cex.custody.app;

import com.cex.custody.platform.CustodyEngine;
import com.cex.custody.platform.PlatformConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 平台装配。默认使用内存仓储 + 模拟节点，因此进程可以直接启动；
 * 把 custody.node.mode 改为 remote 即接入真实节点，引擎与业务代码不变。
 */
@Configuration
@EnableConfigurationProperties(NodeProperties.class)
public class CustodyConfiguration {

    private static final Logger log = LoggerFactory.getLogger(CustodyConfiguration.class);

    @Bean
    public PlatformConfig platformConfig() {
        return PlatformConfig.standalone();
    }

    @Bean
    public CustodyEngine custodyEngine(PlatformConfig config, NodeProperties nodes) {
        return new CustodyEngine(config, nodes.toNodeConfigs(), nodes.tokenAssets(),
                message -> log.info(message));
    }
}