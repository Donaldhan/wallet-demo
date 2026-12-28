package com.cex.custody.chains.btc;

import com.cex.custody.chains.Bytes;
import com.cex.custody.core.CustodyException;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * BIP-174 PSBT v0 序列化与解析。
 *
 * 结构：magic || global map || input map * N || output map * N，
 * 每个 map 由若干 key-value 组成，以 0x00 结尾。
 *
 * 本实现覆盖托管场景必需的字段：
 *   global  0x00 unsigned_tx、0xFB version
 *   input   0x00 witness_utxo、0x02 sighash_type、0xFC 专有字段（签名公钥）
 * 专有字段 0xFC 让签名平台在不持有私钥的情况下也能还原 scriptCode 与地址。
 */
public final class Psbt {

    public static final byte[] MAGIC = new byte[]{0x70, 0x73, 0x62, 0x74, (byte) 0xff};
    private static final byte[] PROP_PUBKEY_KEY = Bytes.concat(new byte[]{(byte) 0xFC},
            "pubkey".getBytes(java.nio.charset.StandardCharsets.UTF_8));

    public record UtxoInput(String txid, int vout, long value, byte[] scriptPubKey, byte[] pubKey, int sighashType) {
    }

    public record Prevout(int index, long value, byte[] scriptPubKey, byte[] pubKey, int sighashType) {
    }

    public record Parsed(BtcTx unsignedTx, List<Prevout> prevouts) {
    }

    private Psbt() {
    }

    public static byte[] serialize(BtcTx unsignedTx, List<UtxoInput> utxos) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(MAGIC);
        // 全局 map
        writeEntry(out, new byte[]{0x00}, unsignedTx.serialize(false));
        writeEntry(out, new byte[]{(byte) 0xFB}, Bytes.u32le(2));
        out.write(0x00);
        // 输入 map
        for (UtxoInput utxo : utxos) {
            writeEntry(out, new byte[]{0x00}, txOut(utxo.value(), utxo.scriptPubKey()));
            writeEntry(out, new byte[]{0x02}, Bytes.u32le(utxo.sighashType()));
            if (utxo.pubKey() != null && utxo.pubKey().length > 0) {
                writeEntry(out, PROP_PUBKEY_KEY, utxo.pubKey());
            }
            out.write(0x00);
        }
        // 输出 map：托管交易不需要额外输出元数据
        for (int i = 0; i < unsignedTx.outputs().size(); i++) {
            out.write(0x00);
        }
        return out.toByteArray();
    }

    public static Parsed parse(byte[] psbtBytes) {
        if (psbtBytes.length < MAGIC.length) {
            throw new CustodyException("DECODE_INVALID", "PSBT 数据过短");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (psbtBytes[i] != MAGIC[i]) {
                throw new CustodyException("DECODE_INVALID", "PSBT magic 不匹配");
            }
        }
        Cursor cursor = new Cursor(psbtBytes, MAGIC.length);
        byte[] unsignedTxBytes = null;
        while (true) {
            byte[] key = cursor.nextKey();
            if (key == null) {
                break;
            }
            byte[] value = cursor.nextValue();
            if (key.length == 1 && key[0] == 0x00) {
                unsignedTxBytes = value;
            }
        }
        if (unsignedTxBytes == null) {
            throw new CustodyException("DECODE_INVALID", "PSBT 缺少 unsigned_tx");
        }
        BtcTx unsignedTx = BtcTx.parse(unsignedTxBytes);

        List<Prevout> prevouts = new ArrayList<>();
        for (int i = 0; i < unsignedTx.inputs().size(); i++) {
            Prevout prevout = parseInputMap(i, cursor.readMap());
            if (prevout != null) {
                prevouts.add(prevout);
            }
        }
        for (int i = 0; i < unsignedTx.outputs().size(); i++) {
            cursor.readMap();
        }
        return new Parsed(unsignedTx, prevouts);
    }

    private static Prevout parseInputMap(int index, List<byte[][]> entries) {
        long value = -1;
        byte[] script = null;
        byte[] pubKey = null;
        int sighashType = Bip143.SIGHASH_ALL;
        for (byte[][] entry : entries) {
            byte[] key = entry[0];
            byte[] val = entry[1];
            if (key[0] == 0x00) {
                // witness_utxo = TxOut：value(i64le) + script(varbytes)
                Bytes.Reader txOut = new Bytes.Reader(val);
                value = txOut.u64le();
                script = txOut.take((int) txOut.varInt());
            } else if (key[0] == 0x02) {
                sighashType = (int) Bytes.readU32le(val, 0);
            } else if (key[0] == (byte) 0xFC) {
                pubKey = val;
            }
        }
        if (script == null) {
            return null;
        }
        return new Prevout(index, value, script, pubKey, sighashType);
    }

    private static void writeEntry(ByteArrayOutputStream out, byte[] key, byte[] value) {
        out.writeBytes(Bytes.varInt(key.length));
        out.writeBytes(key);
        out.writeBytes(Bytes.varInt(value.length));
        out.writeBytes(value);
    }

    private static byte[] txOut(long value, byte[] script) {
        return Bytes.concat(Bytes.u64le(value), Bytes.varInt(script.length), script);
    }

    /** PSBT 字节游标：负责 key-value 级读取与 map 边界识别 */
    private static final class Cursor {
        private final byte[] data;
        private int pos;

        private Cursor(byte[] data, int pos) {
            this.data = data;
            this.pos = pos;
        }

        /** 返回 null 表示当前 map 已结束 */
        private byte[] nextKey() {
            int len = (int) varInt();
            if (len == 0) {
                return null;
            }
            return take(len);
        }

        private byte[] nextValue() {
            return take((int) varInt());
        }

        /** 读取一个完整 map；调用时游标应位于该 map 的第一个 key 长度处 */
        private List<byte[][]> readMap() {
            List<byte[][]> entries = new ArrayList<>();
            while (true) {
                byte[] key = nextKey();
                if (key == null) {
                    return entries;
                }
                entries.add(new byte[][]{key, nextValue()});
            }
        }

        private long varInt() {
            int first = u8();
            if (first < 0xFD) {
                return first;
            }
            if (first == 0xFD) {
                long v = Bytes.readU16le(data, pos);
                pos += 2;
                return v;
            }
            if (first == 0xFE) {
                long v = Bytes.readU32le(data, pos);
                pos += 4;
                return v;
            }
            long v = Bytes.readU64le(data, pos);
            pos += 8;
            return v;
        }

        private int u8() {
            if (pos >= data.length) {
                throw new CustodyException("DECODE_INVALID", "PSBT 数据不足");
            }
            return data[pos++] & 0xFF;
        }

        private byte[] take(int len) {
            if (len < 0 || pos + len > data.length) {
                throw new CustodyException("DECODE_INVALID", "PSBT 字段越界");
            }
            byte[] out = Bytes.slice(data, pos, pos + len);
            pos += len;
            return out;
        }
    }
}