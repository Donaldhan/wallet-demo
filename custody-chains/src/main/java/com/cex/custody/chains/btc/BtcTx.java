package com.cex.custody.chains.btc;

import com.cex.custody.chains.Bytes;
import com.cex.custody.chains.Digests;
import com.cex.custody.core.CustodyException;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Bitcoin 交易（含 SegWit 见证）。
 * 自行序列化的原因：BIP-143 签名摘要必须逐字节确定，不能被库的版本差异影响。
 *
 * @param witness 每个输入一个见证栈（P2WPKH 为 [sig||sighashType, pubkey]）
 */
public record BtcTx(int version, List<In> inputs, List<Out> outputs, long lockTime) {

    public record In(String txid, int vout, byte[] scriptSig, long sequence, List<byte[]> witness) {
    }

    public record Out(long value, byte[] script) {
    }

    public BtcTx {
        inputs = List.copyOf(inputs);
        outputs = List.copyOf(outputs);
    }

    public static BtcTx empty() {
        return new BtcTx(2, List.of(), List.of(), 0);
    }

    /** @param withWitness 是否输出 BIP-144 见证格式（用于广播与 txid 分离） */
    public byte[] serialize(boolean withWitness) {
        boolean hasWitness = withWitness && inputs.stream().anyMatch(i -> i.witness() != null && !i.witness().isEmpty());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(Bytes.u32le(version));
        if (hasWitness) {
            out.write(0x00);
            out.write(0x01);
        }
        out.writeBytes(Bytes.varInt(inputs.size()));
        for (In in : inputs) {
            out.writeBytes(Bytes.reverse(com.cex.custody.core.Hashing.unhex(in.txid())));
            out.writeBytes(Bytes.u32le(in.vout()));
            out.writeBytes(Bytes.varInt(in.scriptSig().length));
            out.writeBytes(in.scriptSig());
            out.writeBytes(Bytes.u32le(in.sequence()));
        }
        out.writeBytes(Bytes.varInt(outputs.size()));
        for (Out o : outputs) {
            out.writeBytes(Bytes.u64le(o.value()));
            out.writeBytes(Bytes.varInt(o.script().length));
            out.writeBytes(o.script());
        }
        if (hasWitness) {
            for (In in : inputs) {
                List<byte[]> stack = in.witness() == null ? List.of() : in.witness();
                out.writeBytes(Bytes.varInt(stack.size()));
                for (byte[] item : stack) {
                    out.writeBytes(Bytes.varInt(item.length));
                    out.writeBytes(item);
                }
            }
        }
        out.writeBytes(Bytes.u32le(lockTime));
        return out.toByteArray();
    }

    /** txid 只覆盖非见证数据，因此先按无见证格式序列化再做双哈希 */
    public String txidHex() {
        return com.cex.custody.core.Hashing.hex(Bytes.reverse(Digests.sha256d(serialize(false))));
    }

    public static BtcTx parse(byte[] raw) {
        Bytes.Reader reader = new Bytes.Reader(raw);
        int version = (int) reader.u32le();
        int first = reader.u8();
        boolean segwit;
        int inputCount;
        if (first == 0x00) {
            if (reader.u8() != 0x01) {
                throw new CustodyException("DECODE_INVALID", "见证标记非法");
            }
            segwit = true;
            inputCount = (int) reader.varInt();
        } else {
            segwit = false;
            // first 已经是紧凑整数的一部分，回退 1 字节重新读取
            reader = new Bytes.Reader(raw, 4);
            inputCount = (int) reader.varInt();
        }
        List<In> inputs = new ArrayList<>(inputCount);
        for (int i = 0; i < inputCount; i++) {
            byte[] txidLe = reader.take(32);
            int vout = (int) reader.u32le();
            byte[] scriptSig = reader.take((int) reader.varInt());
            long sequence = reader.u32le();
            inputs.add(new In(com.cex.custody.core.Hashing.hex(Bytes.reverse(txidLe)), vout, scriptSig, sequence, List.of()));
        }
        int outputCount = (int) reader.varInt();
        List<Out> outputs = new ArrayList<>(outputCount);
        for (int i = 0; i < outputCount; i++) {
            long value = reader.u64le();
            byte[] script = reader.take((int) reader.varInt());
            outputs.add(new Out(value, script));
        }
        if (segwit) {
            List<In> withWitness = new ArrayList<>(inputs.size());
            for (In in : inputs) {
                int items = reader.shortVec();
                List<byte[]> stack = new ArrayList<>(items);
                for (int k = 0; k < items; k++) {
                    stack.add(reader.take((int) reader.varInt()));
                }
                withWitness.add(new In(in.txid(), in.vout(), in.scriptSig(), in.sequence(), stack));
            }
            inputs = withWitness;
        }
        long lockTime = reader.u32le();
        return new BtcTx(version, inputs, outputs, lockTime);
    }

    /** P2WPKH 输出脚本：OP_0 PUSH20 <hash160> */
    public static byte[] p2wpkhScript(byte[] hash160) {
        return Bytes.concat(new byte[]{0x00, 0x14}, hash160);
    }

    /** P2PKH scriptCode（BIP-143 中 P2WPKH 输入使用） */
    public static byte[] p2pkhScriptCode(byte[] hash160) {
        return Bytes.concat(new byte[]{0x76, (byte) 0xa9, 0x14}, hash160, new byte[]{(byte) 0x88, (byte) 0xac});
    }

    public static boolean isP2wpkh(byte[] script) {
        return script.length == 22 && script[0] == 0x00 && script[1] == 0x14;
    }

    public static boolean isP2pkh(byte[] script) {
        return script.length == 25 && script[0] == 0x76 && script[1] == (byte) 0xa9;
    }
}