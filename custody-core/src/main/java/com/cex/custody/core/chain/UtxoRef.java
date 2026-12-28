package com.cex.custody.core.chain;

import java.math.BigInteger;

/**
 * BTC UTXO 引用。归集与提币必须从 wallet_utxo 的 AVAILABLE 集合中选取，
 * 并通过数据库 CAS 锁定后再构建交易。
 */
public record UtxoRef(String txid, int vout, BigInteger amount, String address) {
}