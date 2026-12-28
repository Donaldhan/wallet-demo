package com.cex.custody.chains.evm;

import com.cex.custody.chains.Bytes;
import com.cex.custody.core.CustodyException;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * 极简 RLP 编解码（Ethereum 黄皮书附录 B）。
 * 只覆盖 EIP-1559 交易需要的两种类型：字节串与列表。
 *
 * 自行实现而非依赖库，是为了让 EIP-1559 签名字节逐字节可审计。
 */
public final class Rlp {

    /** 解码结果：list 非空表示列表，否则 bytes 为字节串 */
    public record Item(byte[] bytes, List<Item> list) {
        public boolean isList() {
            return list != null;
        }

        public BigInteger asBigInteger() {
            return bytes.length == 0 ? BigInteger.ZERO : new BigInteger(1, bytes);
        }

        public String asHex() {
            return "0x" + com.cex.custody.core.Hashing.hex(bytes);
        }
    }

    private Rlp() {
    }

    public static byte[] encodeBytes(byte[] data) {
        if (data.length == 1 && (data[0] & 0xFF) < 0x80) {
            return data;
        }
        return Bytes.concat(header(0x80, data.length), data);
    }

    /** 整数按最短大端字节串编码，0 编码为空串 */
    public static byte[] encodeBigInteger(BigInteger value) {
        if (value == null || value.signum() == 0) {
            return encodeBytes(new byte[0]);
        }
        byte[] raw = value.toByteArray();
        if (raw[0] == 0 && raw.length > 1) {
            raw = Bytes.slice(raw, 1, raw.length);
        }
        return encodeBytes(raw);
    }

    public static byte[] encodeList(List<byte[]> encodedItems) {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        for (byte[] item : encodedItems) {
            payload.writeBytes(item);
        }
        byte[] body = payload.toByteArray();
        return Bytes.concat(header(0xC0, body.length), body);
    }

    public static Item decode(byte[] data) {
        int[] pos = {0};
        Item item = decodeItem(data, pos);
        if (pos[0] != data.length) {
            throw new CustodyException("DECODE_INVALID", "RLP 尾部存在多余字节");
        }
        return item;
    }

    private static Item decodeItem(byte[] data, int[] pos) {
        if (pos[0] >= data.length) {
            throw new CustodyException("DECODE_INVALID", "RLP 数据不足");
        }
        int prefix = data[pos[0]] & 0xFF;
        if (prefix <= 0x7F) {
            pos[0]++;
            return new Item(new byte[]{(byte) prefix}, null);
        }
        if (prefix <= 0xB7) {
            int len = prefix - 0x80;
            pos[0]++;
            return new Item(take(data, pos, len), null);
        }
        if (prefix <= 0xBF) {
            int lenOfLen = prefix - 0xB7;
            pos[0]++;
            int len = (int) readLength(data, pos, lenOfLen);
            return new Item(take(data, pos, len), null);
        }
        int len;
        if (prefix <= 0xF7) {
            len = prefix - 0xC0;
            pos[0]++;
        } else {
            int lenOfLen = prefix - 0xF7;
            pos[0]++;
            len = (int) readLength(data, pos, lenOfLen);
        }
        int end = pos[0] + len;
        if (end > data.length) {
            throw new CustodyException("DECODE_INVALID", "RLP 列表长度越界");
        }
        List<Item> items = new ArrayList<>();
        while (pos[0] < end) {
            items.add(decodeItem(data, pos));
        }
        return new Item(null, items);
    }

    /** 把解码结果重新编码，用于从已签名交易还原签名字段之前的原始前缀 */
    public static byte[] encodeItem(Item item) {
        if (item.isList()) {
            List<byte[]> children = new ArrayList<>(item.list().size());
            for (Item child : item.list()) {
                children.add(encodeItem(child));
            }
            return encodeList(children);
        }
        return encodeBytes(item.bytes());
    }

    private static long readLength(byte[] data, int[] pos, int lenOfLen) {
        if (pos[0] + lenOfLen > data.length) {
            throw new CustodyException("DECODE_INVALID", "RLP 长度字段越界");
        }
        long len = 0;
        for (int i = 0; i < lenOfLen; i++) {
            len = (len << 8) | (data[pos[0] + i] & 0xFFL);
        }
        pos[0] += lenOfLen;
        return len;
    }

    private static byte[] take(byte[] data, int[] pos, int len) {
        if (len < 0 || pos[0] + len > data.length) {
            throw new CustodyException("DECODE_INVALID", "RLP 字节串越界");
        }
        byte[] out = Bytes.slice(data, pos[0], pos[0] + len);
        pos[0] += len;
        return out;
    }

    private static byte[] header(int base, int len) {
        if (len <= 55) {
            return new byte[]{(byte) (base + len)};
        }
        byte[] lenBytes = BigInteger.valueOf(len).toByteArray();
        if (lenBytes[0] == 0) {
            lenBytes = Bytes.slice(lenBytes, 1, lenBytes.length);
        }
        return Bytes.concat(new byte[]{(byte) (base + 55 + lenBytes.length)}, lenBytes);
    }
}