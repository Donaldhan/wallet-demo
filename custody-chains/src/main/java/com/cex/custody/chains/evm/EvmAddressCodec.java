package com.cex.custody.chains.evm;

import com.cex.custody.chains.Bytes;
import com.cex.custody.chains.Digests;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.AddressCodec;

import java.util.Arrays;
import java.util.Locale;

/**
 * EVM 地址编解码：0x + 20 字节，大小写遵循 EIP-55 校验和。
 * 派生规则：keccak256(uncompressed_pubkey[1..])[12..32]。
 */
public final class EvmAddressCodec implements AddressCodec {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    @Override
    public boolean isValid(String address) {
        if (address == null) {
            return false;
        }
        String value = address.trim();
        if (value.length() != 42 || !value.startsWith("0x")) {
            return false;
        }
        String body = value.substring(2);
        for (char c : body.toCharArray()) {
            boolean hexChar = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hexChar) {
                return false;
            }
        }
        boolean allLower = body.equals(body.toLowerCase(Locale.ROOT));
        boolean allUpper = body.equals(body.toUpperCase(Locale.ROOT));
        if (allLower || allUpper) {
            // 全小写/全大写视为未提供校验和，合法但必须归一化后再比较
            return true;
        }
        return checksum(Bytes.slice(com.cex.custody.core.Hashing.unhex(body), 0, 20)).equals(value);
    }

    @Override
    public String deriveFromPublicKey(byte[] publicKey) {
        byte[] uncompressed;
        if (publicKey.length == 33) {
            // 压缩公钥先解压，避免 keccak 输入错误
            uncompressed = com.cex.custody.chains.Secp256k1.CURVE.getCurve()
                    .decodePoint(publicKey).getEncoded(false);
        } else if (publicKey.length == 65) {
            uncompressed = publicKey;
        } else {
            throw new CustodyException("KEY_INVALID", "EVM 公钥必须为 33 或 65 字节");
        }
        byte[] hash = Digests.keccak256(Arrays.copyOfRange(uncompressed, 1, uncompressed.length));
        return checksum(Arrays.copyOfRange(hash, 12, 32));
    }

    @Override
    public String normalize(String address) {
        if (address == null) {
            return null;
        }
        String value = address.trim();
        if (value.length() != 42) {
            return value;
        }
        return value.toLowerCase(Locale.ROOT);
    }

    /** EIP-55：keccak256(小写地址) 的每个 nibble 决定对应字符大小写 */
    public static String checksum(byte[] address20) {
        if (address20.length != 20) {
            throw new CustodyException("ADDRESS_INVALID", "EVM 地址必须为 20 字节");
        }
        String lower = toHex(address20);
        byte[] hash = Digests.keccak256(lower.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        StringBuilder out = new StringBuilder("0x");
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            int nibble = (hash[i / 2] >> (4 * (1 - i % 2))) & 0x0F;
            out.append(nibble >= 8 ? Character.toUpperCase(c) : c);
        }
        return out.toString();
    }

    public static String toHex(byte[] data) {
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            out[i * 2] = HEX[(data[i] >> 4) & 0x0F];
            out[i * 2 + 1] = HEX[data[i] & 0x0F];
        }
        return new String(out);
    }

    /** 地址 -> 20 字节；非法直接抛错 */
    public static byte[] toBytes(String address) {
        String value = address.trim();
        if (value.startsWith("0x") || value.startsWith("0X")) {
            value = value.substring(2);
        }
        if (value.length() != 40) {
            throw new CustodyException("ADDRESS_INVALID", "EVM 地址长度必须为 40 个十六进制字符: " + address);
        }
        return com.cex.custody.core.Hashing.unhex(value);
    }

    /** 左补零到 32 字节，用于 ABI 参数编码 */
    public static byte[] pad32(byte[] data) {
        if (data.length > 32) {
            throw new CustodyException("ENCODE_INVALID", "ABI 参数超过 32 字节");
        }
        byte[] out = new byte[32];
        System.arraycopy(data, 0, out, 32 - data.length, data.length);
        return out;
    }
}