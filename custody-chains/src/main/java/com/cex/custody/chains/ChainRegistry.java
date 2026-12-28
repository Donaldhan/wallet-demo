package com.cex.custody.chains;

import com.cex.custody.chains.btc.BtcAdapter;
import com.cex.custody.chains.btc.BtcFeeEstimator;
import com.cex.custody.chains.btc.BtcTxDecoder;
import com.cex.custody.chains.evm.EvmAdapter;
import com.cex.custody.chains.sol.SolAdapter;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.ChainAdapter;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 链适配器注册表。业务层只通过 chain_code 取适配器，
 * 新增链（例如 TRON）只在这里注册，不改动任何业务流程。
 */
public final class ChainRegistry {

    private final Map<String, ChainAdapter> adapters = new LinkedHashMap<>();

    public static ChainRegistry standalone(BtcTxDecoder.PrevoutValueSource prevoutSource, long evmChainId) {
        ChainRegistry registry = new ChainRegistry();
        registry.register(new BtcAdapter(new BtcFeeEstimator(10), prevoutSource, false));
        registry.register(new EvmAdapter(evmChainId, "ETH"));
        registry.register(new SolAdapter());
        return registry;
    }

    public void register(ChainAdapter adapter) {
        adapters.put(adapter.chain().code(), adapter);
    }

    public ChainAdapter get(String chainCode) {
        ChainAdapter adapter = adapters.get(Chain.of(chainCode).code());
        if (adapter == null) {
            throw new CustodyException("CHAIN_UNSUPPORTED", "未注册的链: " + chainCode);
        }
        return adapter;
    }

    public ChainAdapter get(Chain chain) {
        return get(chain.code());
    }

    public Map<String, ChainAdapter> all() {
        return Map.copyOf(adapters);
    }
}