package com.cex.custody.core.chain;

/**
 * 单链节点端点：RPC + 扫描。真实部署中每条链对应一组节点连接，
 * 因此不做「一个客户端扫所有链」的抽象。
 *
 * 实现分两类：
 *   - 模拟节点（本地出块，用于无外部依赖的联调与用例）
 *   - 真实节点（Bitcoin Core / EVM JSON-RPC / Solana JSON-RPC）
 */
public interface ChainNode extends ChainRpc, ChainScanner {
}