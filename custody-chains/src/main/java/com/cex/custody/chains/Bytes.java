package com.cex.custody.chains;

import com.cex.custody.core.CustodyException;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.Arrays;

/**
 * 字节工具：序列化格式（Bitcoin varint、Solana compact-u16、小端整数）
 * 必须逐字节可控，因此不使用 JSON/序列化框架。
 */
public final class Bytes {

    private Bytes() {
    }

    public static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return out.toByteArray();
    }

    public static byte[] slice(byte[] src, int from, int to) {
        return Arrays.copyOfRange(src, from, to);
    }

    public static byte[] reverse(byte[] src) {
        byte[] dst = new byte[src.length];
        for (int i = 0; i < src.length; i++) {
            dst[i] = src[src.length - 1 - i];
        }
        return dst;
    }

    public static byte[] u32le(long value) {
        return new byte[]{(byte) value, (byte) (value >>> 8), (byte) (value >>> 16), (byte) (value >>> 24)};
    }

    public static byte[] u64le(long value) {
        byte[] out = new byte[8];
        for (int i = 0; i < 8; i++) {
            out[i] = (byte) (value >>> (8 * i));
        }
        return out;
    }

    public static byte[] u64le(BigInteger value) {
        if (value.bitLength() > 63) {
            throw new CustodyException("AMOUNT_OVERFLOW", "金额超出 64 位: " + value);
        }
        return u64le(value.longValueExact());
    }

    public static byte[] u16le(int value) {
        return new byte[]{(byte) value, (byte) (value >>> 8)};
    }

    public static long readU32le(byte[] src, int off) {
        return (src[off] & 0xFFL)
                | (src[off + 1] & 0xFFL) << 8
                | (src[off + 2] & 0xFFL) << 16
                | (src[off + 3] & 0xFFL) << 24;
    }

    public static long readU64le(byte[] src, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) {
            v = (v << 8) | (src[off + i] & 0xFFL);
        }
        return v;
    }

    public static int readU16le(byte[] src, int off) {
        return (src[off] & 0xFF) | (src[off + 1] & 0xFF) << 8;
    }

    /** 固定 32 字节大端标量 */
    public static byte[] to32(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] out = new byte[32];
        if (raw.length > 32) {
            System.arraycopy(raw, raw.length - 32, out, 0, 32);
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        }
        return out;
    }

    public static String hex(byte[] data) {
        return com.cex.custody.core.Hashing.hex(data);
    }

    /** Bitcoin CompactSize 变长整数 */
    public static byte[] varInt(long value) {
        if (value < 0xFD) {
            return new byte[]{(byte) value};
        }
        if (value <= 0xFFFF) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(0xFD);
            out.writeBytes(u16le((int) value));
            return out.toByteArray();
        }
        if (value <= 0xFFFFFFFFL) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(0xFE);
            out.writeBytes(u32le(value));
            return out.toByteArray();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.writeBytes(u64le(value));
        return out.toByteArray();
    }

    /** Solana compact-u16（最多 3 字节） */
    public static byte[] shortVec(int value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int v = value;
        while (true) {
            int elem = v & 0x7F;
            v >>= 7;
            if (v == 0) {
                out.write(elem);
                break;
            }
            out.write(elem | 0x80);
        }
        return out.toByteArray();
    }

    /** 顺序字节读游标，越界立即失败，避免解析脏数据时静默错位 */
    public static final class Reader {
        private final byte[] data;
        private int pos;

        public Reader(byte[] data) {
            this.data = data;
        }

        public Reader(byte[] data, int pos) {
            this.data = data;
            this.pos = pos;
        }

        public int position() {
            return pos;
        }

        public boolean hasMore() {
            return pos < data.length;
        }

        public int u8() {
            require(1);
            return data[pos++] & 0xFF;
        }

        public byte[] take(int len) {
            if (len < 0) {
                throw new CustodyException("DECODE_INVALID", "负长度");
            }
            require(len);
            byte[] out = Arrays.copyOfRange(data, pos, pos + len);
            pos += len;
            return out;
        }

        public long u32le() {
            require(4);
            long v = Bytes.readU32le(data, pos);
            pos += 4;
            return v;
        }

        public long u64le() {
            require(8);
            long v = Bytes.readU64le(data, pos);
            pos += 8;
            return v;
        }

        /** Bitcoin CompactSize */
        public long varInt() {
            int first = u8();
            if (first < 0xFD) {
                return first;
            }
            if (first == 0xFD) {
                require(2);
                int v = Bytes.readU16le(data, pos);
                pos += 2;
                return v;
            }
            if (first == 0xFE) {
                return u32le();
            }
            return u64le();
        }

        /** Solana compact-u16 */
        public int shortVec() {
            int value = 0;
            int shift = 0;
            while (true) {
                int elem = u8();
                value |= (elem & 0x7F) << shift;
                if ((elem & 0x80) == 0) {
                    break;
                }
                shift += 7;
                if (shift > 14) {
                    throw new CustodyException("DECODE_INVALID", "compact-u16 溢出");
                }
            }
            return value;
        }

        private void require(int len) {
            if (pos + len > data.length) {
                throw new CustodyException("DECODE_INVALID", "数据长度不足，需要 " + len + " 字节，剩余 " + (data.length - pos));
            }
        }
    }
}