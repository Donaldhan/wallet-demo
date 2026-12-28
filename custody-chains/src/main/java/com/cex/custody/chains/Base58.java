package com.cex.custody.chains;

import com.cex.custody.core.CustodyException;

import java.math.BigInteger;
import java.util.Arrays;

/**
 * Base58（Bitcoin 字母表）。Solana 地址与签名均用无校验和 Base58，
 * Bitcoin 地址在其上再叠加双哈希校验和。
 */
public final class Base58 {

    private static final char[] ALPHABET =
            "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz".toCharArray();
    private static final int[] INDEXES = new int[128];

    static {
        Arrays.fill(INDEXES, -1);
        for (int i = 0; i < ALPHABET.length; i++) {
            INDEXES[ALPHABET[i]] = i;
        }
    }

    private Base58() {
    }

    public static String encode(byte[] input) {
        if (input.length == 0) {
            return "";
        }
        int zeros = 0;
        while (zeros < input.length && input[zeros] == 0) {
            zeros++;
        }
        byte[] in = Arrays.copyOf(input, input.length);
        char[] encoded = new char[in.length * 2];
        int outputStart = encoded.length;
        for (int inputStart = zeros; inputStart < in.length; ) {
            encoded[--outputStart] = ALPHABET[divmod(in, inputStart, 256, 58)];
            if (in[inputStart] == 0) {
                inputStart++;
            }
        }
        while (outputStart < encoded.length && encoded[outputStart] == ALPHABET[0]) {
            outputStart++;
        }
        while (--zeros >= 0) {
            encoded[--outputStart] = ALPHABET[0];
        }
        return new String(encoded, outputStart, encoded.length - outputStart);
    }

    public static byte[] decode(String input) {
        if (input.isEmpty()) {
            return new byte[0];
        }
        byte[] input58 = new byte[input.length()];
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            int digit = c < 128 ? INDEXES[c] : -1;
            if (digit < 0) {
                throw new CustodyException("ADDRESS_INVALID", "非法 Base58 字符: " + c);
            }
            input58[i] = (byte) digit;
        }
        int zeros = 0;
        while (zeros < input58.length && input58[zeros] == 0) {
            zeros++;
        }
        byte[] decoded = new byte[input.length()];
        int outputStart = decoded.length;
        for (int inputStart = zeros; inputStart < input58.length; ) {
            decoded[--outputStart] = divmod(input58, inputStart, 58, 256);
            if (input58[inputStart] == 0) {
                inputStart++;
            }
        }
        while (outputStart < decoded.length && decoded[outputStart] == 0) {
            outputStart++;
        }
        return Arrays.copyOfRange(decoded, outputStart - zeros, decoded.length);
    }

    /** 带 4 字节双哈希校验和的 Base58（Bitcoin 地址格式） */
    public static String encodeChecked(byte[] payload) {
        byte[] checksum = Arrays.copyOf(Digests.sha256d(payload), 4);
        return encode(Bytes.concat(payload, checksum));
    }

    public static byte[] decodeChecked(String input) {
        byte[] decoded = decode(input);
        if (decoded.length < 5) {
            throw new CustodyException("ADDRESS_INVALID", "地址长度不足");
        }
        byte[] payload = Arrays.copyOfRange(decoded, 0, decoded.length - 4);
        byte[] checksum = Arrays.copyOfRange(decoded, decoded.length - 4, decoded.length);
        if (!Arrays.equals(checksum, Arrays.copyOf(Digests.sha256d(payload), 4))) {
            throw new CustodyException("ADDRESS_INVALID", "地址校验和错误");
        }
        return payload;
    }

    private static byte divmod(byte[] number, int firstDigit, int base, int divisor) {
        int remainder = 0;
        for (int i = firstDigit; i < number.length; i++) {
            int digit = number[i] & 0xFF;
            int temp = remainder * base + digit;
            number[i] = (byte) (temp / divisor);
            remainder = temp % divisor;
        }
        return (byte) remainder;
    }

    public static String toHex(String base58) {
        return com.cex.custody.core.Hashing.hex(decode(base58));
    }

    public static BigInteger toBigInteger(byte[] data) {
        return new BigInteger(1, data);
    }
}