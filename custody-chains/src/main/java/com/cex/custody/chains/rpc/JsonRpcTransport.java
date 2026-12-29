package com.cex.custody.chains.rpc;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * JSON-RPC 传输层。只负责「发一个方法调用，返回 result 节点」，
 * 不关心业务语义，也不缓存任何状态。
 *
 * 单独抽出接口的目的：BTC / SOL 节点实现可以完全用固定 JSON 夹具做离线用例，
 * 不需要真的起一条链；EVM 走 web3j typed API，不经过本接口。
 */
public interface JsonRpcTransport {

    /**
     * @param method JSON-RPC 方法名，例如 getblockcount
     * @param params 参数数组，按节点文档顺序排列
     * @return result 节点；节点返回 result:null 时为空值节点
     * @throws JsonRpcException 节点返回 error 对象（业务级拒绝）
     * @throws com.cex.custody.core.CustodyException 网络不可用 / HTTP 错误
     */
    JsonNode call(String method, List<Object> params);

    default JsonNode call(String method) {
        return call(method, List.of());
    }
}