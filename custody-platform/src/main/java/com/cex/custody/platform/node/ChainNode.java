package com.cex.custody.platform.node;

import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.core.chain.ChainScanner;

/**
 * 单链节点端点：RPC + 扫描。真实部署中每条链对应一组节点连接，
 * 因此不做「一个客户端扫所有链」的抽象。
 */
public interface ChainNode extends ChainRpc, ChainScanner {
}