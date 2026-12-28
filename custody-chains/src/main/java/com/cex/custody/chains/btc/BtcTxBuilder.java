package com.cex.custody.chains.btc;

import com.cex.custody.chains.Digests;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.SignatureScheme;
import com.cex.custody.core.chain.TransferRequest;
import com.cex.custody.core.chain.TxBuilder;
import com.cex.custody.core.chain.UnsignedTx;
import com.cex.custody.core.chain.UtxoRef;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * BTC 交易构建器：UTXO 组装 -> PSBT -> 每输入 BIP-143 摘要。
 *
 * 输出顺序固定：output[0] = 付款，output[1] = 找零（若有）。
 * 固定顺序让解码器可以独立判定金额，不依赖业务传入的字段。
 */
public final class BtcTxBuilder implements TxBuilder {

    public static final long DUST_THRESHOLD = 546;
    private static final long SEQUENCE = 0xFFFFFFFDL;

    private final BtcAddressCodec codec;
    private final BtcFeeEstimator feeEstimator;

    public BtcTxBuilder(BtcAddressCodec codec, BtcFeeEstimator feeEstimator) {
        this.codec = codec;
        this.feeEstimator = feeEstimator;
    }

    @Override
    public UnsignedTx build(TransferRequest request) {
        if (request.utxos() == null || request.utxos().isEmpty()) {
            throw new CustodyException("UTXO_EMPTY", "BTC 交易必须提供可用 UTXO");
        }
        if (request.fromPublicKey() == null || request.fromPublicKey().length != 33) {
            throw new CustodyException("KEY_INVALID", "BTC 需要 33 字节压缩公钥以生成 P2WPKH scriptCode");
        }
        if (!codec.isValid(request.toAddress())) {
            throw new CustodyException("ADDRESS_INVALID", "非法收款地址: " + request.toAddress());
        }

        List<UtxoRef> utxos = request.utxos();
        BigInteger totalIn = utxos.stream()
                .map(UtxoRef::amount)
                .reduce(BigInteger.ZERO, BigInteger::add);

        BigInteger fee = feeEstimator.quote(request).estimatedFee();
        if (request.feeLimit() != null && fee.compareTo(request.feeLimit()) > 0) {
            throw new CustodyException("FEE_LIMIT_EXCEEDED",
                    "预估手续费 " + fee + " 超过上限 " + request.feeLimit());
        }
        BigInteger change = totalIn.subtract(request.amount()).subtract(fee);
        if (change.signum() < 0) {
            throw new CustodyException("INSUFFICIENT_FUNDS",
                    "UTXO 合计 " + totalIn + " 不足以支付 " + request.amount() + " + 手续费 " + fee);
        }

        byte[] fromScript = BtcTx.p2wpkhScript(Digests.hash160(request.fromPublicKey()));
        byte[] toScript = codec.scriptPubKey(request.toAddress());

        List<BtcTx.Out> outputs = new ArrayList<>();
        outputs.add(new BtcTx.Out(request.amount().longValueExact(), toScript));
        boolean hasChange = change.compareTo(BigInteger.valueOf(DUST_THRESHOLD)) >= 0;
        if (hasChange) {
            outputs.add(new BtcTx.Out(change.longValueExact(), fromScript));
        }

        List<BtcTx.In> inputs = new ArrayList<>();
        for (UtxoRef utxo : utxos) {
            inputs.add(new BtcTx.In(utxo.txid(), utxo.vout(), new byte[0], SEQUENCE, List.of()));
        }
        BtcTx unsigned = new BtcTx(2, inputs, outputs, 0);

        // 每个输入各自一个 BIP-143 摘要
        List<byte[]> sighashes = new ArrayList<>(inputs.size());
        for (int i = 0; i < inputs.size(); i++) {
            sighashes.add(Bip143.sighash(unsigned, i,
                    BtcTx.p2pkhScriptCode(Digests.hash160(request.fromPublicKey())),
                    utxos.get(i).amount().longValueExact(),
                    Bip143.SIGHASH_ALL));
        }

        List<Psbt.UtxoInput> psbtInputs = new ArrayList<>(inputs.size());
        for (int i = 0; i < inputs.size(); i++) {
            UtxoRef utxo = utxos.get(i);
            psbtInputs.add(new Psbt.UtxoInput(utxo.txid(), utxo.vout(),
                    utxo.amount().longValueExact(), fromScript, request.fromPublicKey(), Bip143.SIGHASH_ALL));
        }

        Map<String, String> meta = Map.of(
                "unsigned_txid", unsigned.txidHex(),
                "fee", fee.toString(),
                "change", change.toString(),
                "has_change", String.valueOf(hasChange),
                "input_count", String.valueOf(inputs.size()),
                "sighash", "SIGHASH_ALL(BIP143)");

        return new UnsignedTx(Chain.BTC, "PSBT", Psbt.serialize(unsigned, psbtInputs),
                sighashes, SignatureScheme.ECDSA_SECP256K1, meta);
    }

    /**
     * 用签名回填见证栈。signatures[i] 为 64 字节 r||s，
     * 见证格式为 [DER 签名 || sighashType, 公钥]。
     */
    @Override
    public byte[] assemble(UnsignedTx unsigned, List<byte[]> signatures) {
        Psbt.Parsed parsed = Psbt.parse(unsigned.payload());
        if (signatures.size() != parsed.prevouts().size()) {
            throw new CustodyException("SIGN_COUNT_MISMATCH",
                    "签名数量 " + signatures.size() + " 与输入数量 " + parsed.prevouts().size() + " 不一致");
        }
        List<BtcTx.In> inputs = new ArrayList<>();
        for (int i = 0; i < parsed.unsignedTx().inputs().size(); i++) {
            BtcTx.In in = parsed.unsignedTx().inputs().get(i);
            Psbt.Prevout prevout = parsed.prevouts().get(i);
            if (prevout.pubKey() == null) {
                throw new CustodyException("PSBT_INCOMPLETE", "输入 " + i + " 缺少签名公钥");
            }
            byte[] der = derEncode(signatures.get(i));
            byte[] sigWithType = com.cex.custody.chains.Bytes.concat(der, new byte[]{(byte) prevout.sighashType()});
            inputs.add(new BtcTx.In(in.txid(), in.vout(), new byte[0], in.sequence(),
                    List.of(sigWithType, prevout.pubKey())));
        }
        return new BtcTx(parsed.unsignedTx().version(), inputs,
                parsed.unsignedTx().outputs(), parsed.unsignedTx().lockTime()).serialize(true);
    }

    /** 64 字节 r||s 转 DER（BIP-66 严格编码） */
    static byte[] derEncode(byte[] rs) {
        if (rs.length != 64) {
            throw new CustodyException("SIGN_INVALID", "ECDSA 签名必须为 64 字节");
        }
        byte[] r = trimLeadingZeros(com.cex.custody.chains.Bytes.slice(rs, 0, 32));
        byte[] s = trimLeadingZeros(com.cex.custody.chains.Bytes.slice(rs, 32, 64));
        if ((r[0] & 0x80) != 0) {
            r = com.cex.custody.chains.Bytes.concat(new byte[]{0x00}, r);
        }
        if ((s[0] & 0x80) != 0) {
            s = com.cex.custody.chains.Bytes.concat(new byte[]{0x00}, s);
        }
        int total = 4 + r.length + s.length;
        return com.cex.custody.chains.Bytes.concat(
                new byte[]{0x30, (byte) total, 0x02, (byte) r.length}, r,
                new byte[]{0x02, (byte) s.length}, s);
    }

    /** DER -> 64 字节 r||s */
    static byte[] derDecode(byte[] der) {
        if (der.length < 8 || der[0] != 0x30) {
            throw new CustodyException("SIGN_INVALID", "非法 DER 签名");
        }
        int pos = 2;
        if (der[pos] != 0x02) {
            throw new CustodyException("SIGN_INVALID", "DER 缺少 r 标记");
        }
        int rLen = der[pos + 1] & 0xFF;
        byte[] r = com.cex.custody.chains.Bytes.slice(der, pos + 2, pos + 2 + rLen);
        pos = pos + 2 + rLen;
        if (der[pos] != 0x02) {
            throw new CustodyException("SIGN_INVALID", "DER 缺少 s 标记");
        }
        int sLen = der[pos + 1] & 0xFF;
        byte[] s = com.cex.custody.chains.Bytes.slice(der, pos + 2, pos + 2 + sLen);
        return com.cex.custody.chains.Bytes.concat(leftPad32(r), leftPad32(s));
    }

    private static byte[] trimLeadingZeros(byte[] value) {
        int i = 0;
        while (i < value.length - 1 && value[i] == 0) {
            i++;
        }
        return com.cex.custody.chains.Bytes.slice(value, i, value.length);
    }

    private static byte[] leftPad32(byte[] value) {
        byte[] out = new byte[32];
        byte[] trimmed = trimLeadingZeros(value);
        if (trimmed.length > 32) {
            throw new CustodyException("SIGN_INVALID", "DER 整数超出 32 字节");
        }
        System.arraycopy(trimmed, 0, out, 32 - trimmed.length, trimmed.length);
        return out;
    }
}