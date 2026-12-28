package com.cex.custody.chains.btc;

import com.cex.custody.chains.Digests;
import com.cex.custody.chains.Secp256k1;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.DecodedTx;
import com.cex.custody.core.chain.TxDecoder;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * BTC 交易解码与验签。
 *
 * 验签必须重算 BIP-143 摘要，而摘要包含前一输出的金额，
 * 因此已签名交易需要外部提供 prevout 金额（来自 wallet_utxo）。
 * 若金额缺失则只做结构解析，signatureValid 置 false 并在 meta 中标记，绝不默认通过。
 */
public final class BtcTxDecoder implements TxDecoder {

    @FunctionalInterface
    public interface PrevoutValueSource {
        /** @return 该 prevout 的金额（satoshi）；未知返回 null */
        BigInteger valueOf(String txid, int vout);
    }

    private final BtcAddressCodec codec;
    private final PrevoutValueSource prevoutSource;

    public BtcTxDecoder(BtcAddressCodec codec, PrevoutValueSource prevoutSource) {
        this.codec = codec;
        this.prevoutSource = prevoutSource;
    }

    @Override
    public DecodedTx decodeUnsigned(byte[] payload) {
        Psbt.Parsed parsed = Psbt.parse(payload);
        BtcTx tx = parsed.unsignedTx();
        if (parsed.prevouts().size() != tx.inputs().size()) {
            throw new CustodyException("PSBT_INCOMPLETE", "PSBT 输入数与前导信息不一致");
        }
        BigInteger totalIn = BigInteger.ZERO;
        String fromAddress = null;
        for (Psbt.Prevout prevout : parsed.prevouts()) {
            totalIn = totalIn.add(BigInteger.valueOf(prevout.value()));
            if (fromAddress == null) {
                fromAddress = prevout.pubKey() == null ? null
                        : codec.addressFromScript(BtcTx.p2wpkhScript(Digests.hash160(prevout.pubKey())));
            }
        }
        BigInteger totalOut = tx.outputs().stream()
                .map(o -> BigInteger.valueOf(o.value()))
                .reduce(BigInteger.ZERO, BigInteger::add);

        String toAddress = tx.outputs().isEmpty() ? null : codec.addressFromScript(tx.outputs().get(0).script());
        BigInteger amount = tx.outputs().isEmpty() ? BigInteger.ZERO : BigInteger.valueOf(tx.outputs().get(0).value());

        Map<String, String> meta = new HashMap<>();
        meta.put("unsigned_txid", tx.txidHex());
        meta.put("input_count", String.valueOf(tx.inputs().size()));
        meta.put("output_count", String.valueOf(tx.outputs().size()));
        meta.put("change_address", tx.outputs().size() > 1
                ? String.valueOf(codec.addressFromScript(tx.outputs().get(1).script())) : "");
        meta.put("from_source", "psbt_proprietary_pubkey");

        return new DecodedTx(Chain.BTC, "PSBT", tx.txidHex(), false,
                fromAddress, toAddress, amount, totalIn.subtract(totalOut),
                null, null, null, null, meta);
    }

    @Override
    public DecodedTx decodeSigned(byte[] rawTx) {
        BtcTx tx = BtcTx.parse(rawTx);
        boolean allValid = true;
        String fromAddress = null;
        BigInteger totalIn = BigInteger.ZERO;

        for (BtcTx.In in : tx.inputs()) {
            List<byte[]> witness = in.witness();
            if (witness == null || witness.size() < 2) {
                allValid = false;
                continue;
            }
            byte[] sigWithType = witness.get(0);
            byte[] pubKey = witness.get(1);
            if (sigWithType.length < 2) {
                allValid = false;
                continue;
            }
            int sighashType = sigWithType[sigWithType.length - 1] & 0xFF;
            byte[] der = Arrays.copyOfRange(sigWithType, 0, sigWithType.length - 1);

            BigInteger prevoutValue = prevoutSource == null ? null : prevoutSource.valueOf(in.txid(), in.vout());
            if (prevoutValue == null) {
                allValid = false;
            } else {
                totalIn = totalIn.add(prevoutValue);
                byte[] sighash = Bip143.sighash(tx, indexOf(tx, in),
                        BtcTx.p2pkhScriptCode(Digests.hash160(pubKey)),
                        prevoutValue.longValueExact(), sighashType);
                if (!Secp256k1.verify(pubKey, sighash, BtcTxBuilder.derDecode(der))) {
                    allValid = false;
                }
            }
            if (fromAddress == null) {
                fromAddress = codec.deriveFromPublicKey(pubKey);
            }
        }

        BigInteger totalOut = tx.outputs().stream()
                .map(o -> BigInteger.valueOf(o.value()))
                .reduce(BigInteger.ZERO, BigInteger::add);
        String toAddress = tx.outputs().isEmpty() ? null : codec.addressFromScript(tx.outputs().get(0).script());
        BigInteger amount = tx.outputs().isEmpty() ? BigInteger.ZERO : BigInteger.valueOf(tx.outputs().get(0).value());

        Map<String, String> meta = new HashMap<>();
        meta.put("input_count", String.valueOf(tx.inputs().size()));
        meta.put("change_address", tx.outputs().size() > 1
                ? String.valueOf(codec.addressFromScript(tx.outputs().get(1).script())) : "");
        if (totalIn.signum() == 0) {
            meta.put("prevout_missing", "true");
        }

        return new DecodedTx(Chain.BTC, "RAW", tx.txidHex(), allValid,
                fromAddress, toAddress, amount,
                totalIn.subtract(totalOut), null, null, null, null, meta);
    }

    private static int indexOf(BtcTx tx, BtcTx.In target) {
        for (int i = 0; i < tx.inputs().size(); i++) {
            if (tx.inputs().get(i) == target) {
                return i;
            }
        }
        // 记录对象可能已被复制，退化按字段匹配
        for (int i = 0; i < tx.inputs().size(); i++) {
            BtcTx.In in = tx.inputs().get(i);
            if (in.txid().equals(target.txid()) && in.vout() == target.vout()) {
                return i;
            }
        }
        throw new CustodyException("DECODE_INVALID", "找不到输入下标");
    }

    /** 便捷工具：用固定金额表构造 prevout 数据源（测试与离线校验使用） */
    public static PrevoutValueSource fixedPrevouts(Map<String, BigInteger> values) {
        return (txid, vout) -> values.get(txid + ":" + vout);
    }
}