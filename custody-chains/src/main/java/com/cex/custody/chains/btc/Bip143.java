package com.cex.custody.chains.btc;

import com.cex.custody.chains.Bytes;
import com.cex.custody.chains.Digests;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * BIP-143（SegWit v0）签名摘要。
 *
 * preimage = nVersion || hashPrevouts || hashSequence || outpoint || scriptCode
 *          || amount || nSequence || hashOutputs || nLockTime || sighashType
 *
 * 只支持 SIGHASH_ALL，工程上足够覆盖归集与提币，且避免 anyone-can-pay 的误用。
 */
public final class Bip143 {

    public static final int SIGHASH_ALL = 0x01;

    private Bip143() {
    }

    public static byte[] sighash(BtcTx tx, int inputIndex, byte[] scriptCode, long amount, int sighashType) {
        ByteArrayOutputStream prevouts = new ByteArrayOutputStream();
        ByteArrayOutputStream sequences = new ByteArrayOutputStream();
        for (BtcTx.In in : tx.inputs()) {
            prevouts.writeBytes(Bytes.reverse(com.cex.custody.core.Hashing.unhex(in.txid())));
            prevouts.writeBytes(Bytes.u32le(in.vout()));
            sequences.writeBytes(Bytes.u32le(in.sequence()));
        }
        ByteArrayOutputStream outputs = new ByteArrayOutputStream();
        for (BtcTx.Out out : tx.outputs()) {
            outputs.writeBytes(Bytes.u64le(out.value()));
            outputs.writeBytes(Bytes.varInt(out.script().length));
            outputs.writeBytes(out.script());
        }
        byte[] hashPrevouts = Digests.sha256d(prevouts.toByteArray());
        byte[] hashSequence = Digests.sha256d(sequences.toByteArray());
        byte[] hashOutputs = Digests.sha256d(outputs.toByteArray());

        BtcTx.In in = tx.inputs().get(inputIndex);
        ByteArrayOutputStream preimage = new ByteArrayOutputStream();
        preimage.writeBytes(Bytes.u32le(tx.version()));
        preimage.writeBytes(hashPrevouts);
        preimage.writeBytes(hashSequence);
        preimage.writeBytes(Bytes.reverse(com.cex.custody.core.Hashing.unhex(in.txid())));
        preimage.writeBytes(Bytes.u32le(in.vout()));
        preimage.writeBytes(Bytes.varInt(scriptCode.length));
        preimage.writeBytes(scriptCode);
        preimage.writeBytes(Bytes.u64le(amount));
        preimage.writeBytes(Bytes.u32le(in.sequence()));
        preimage.writeBytes(hashOutputs);
        preimage.writeBytes(Bytes.u32le(tx.lockTime()));
        preimage.writeBytes(Bytes.u32le(sighashType));
        return Digests.sha256d(preimage.toByteArray());
    }

    /** 便捷方法：按 P2WPKH 公钥生成 scriptCode 后求摘要 */
    public static List<byte[]> allSighashes(BtcTx tx, List<byte[]> pubKeys, List<Long> amounts) {
        List<byte[]> result = new ArrayList<>(tx.inputs().size());
        for (int i = 0; i < tx.inputs().size(); i++) {
            byte[] scriptCode = BtcTx.p2pkhScriptCode(Digests.hash160(pubKeys.get(i)));
            result.add(sighash(tx, i, scriptCode, amounts.get(i), SIGHASH_ALL));
        }
        return result;
    }
}