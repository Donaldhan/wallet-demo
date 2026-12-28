package com.cex.custody.chains;

import com.cex.custody.chains.btc.BtcAdapter;
import com.cex.custody.chains.btc.BtcFeeEstimator;
import com.cex.custody.chains.btc.BtcTxDecoder;
import com.cex.custody.chains.evm.EvmAdapter;
import com.cex.custody.chains.sol.SolAdapter;
import com.cex.custody.chains.sol.SolPrograms;
import com.cex.custody.core.Chain;
import com.cex.custody.core.chain.DecodedTx;
import com.cex.custody.core.chain.TransferRequest;
import com.cex.custody.core.chain.UnsignedTx;
import com.cex.custody.core.chain.UtxoRef;
import org.bouncycastle.math.ec.rfc8032.Ed25519;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 三条链的「构建 -> 签名 -> 组装 -> 解码验签」闭环测试。
 * 断言重点：解码器独立还原的字段与业务意图完全一致，且签名可验证。
 */
class ChainRoundTripTest {

    private static final SecureRandom RANDOM = new SecureRandom();

    // ---------------------------------------------------------------- BTC

    @Test
    void btcPsbtRoundTrip() {
        BigInteger privateKey = randomScalar(Secp256k1.N);
        byte[] publicKey = Secp256k1.publicKey(Bytes.to32(privateKey), true);

        Map<String, BigInteger> prevouts = new HashMap<>();
        prevouts.put("aa".repeat(32) + ":0", BigInteger.valueOf(100_000L));
        prevouts.put("bb".repeat(32) + ":1", BigInteger.valueOf(50_000L));

        BtcAdapter adapter = new BtcAdapter(new BtcFeeEstimator(10),
                BtcTxDecoder.fixedPrevouts(prevouts), true);
        String from = adapter.addressCodec().deriveFromPublicKey(publicKey);
        String to = adapter.addressCodec().deriveFromPublicKey(
                Secp256k1.publicKey(Bytes.to32(randomScalar(Secp256k1.N)), true));

        TransferRequest request = new TransferRequest(Chain.BTC, "BTC", from, to,
                BigInteger.valueOf(120_000L), BigInteger.valueOf(100_000L), null,
                null, 8, null, null,
                List.of(new UtxoRef("aa".repeat(32), 0, BigInteger.valueOf(100_000L), from),
                        new UtxoRef("bb".repeat(32), 1, BigInteger.valueOf(50_000L), from)),
                publicKey);

        UnsignedTx unsigned = adapter.txBuilder().build(request);
        assertEquals("PSBT", unsigned.format());
        assertEquals(2, unsigned.signPayloads().size());
        assertTrue(unsigned.payload().length > 0);

        List<byte[]> signatures = new ArrayList<>();
        for (byte[] sighash : unsigned.signPayloads()) {
            signatures.add(Secp256k1.sign(Bytes.to32(privateKey), sighash));
        }
        byte[] raw = adapter.txBuilder().assemble(unsigned, signatures);

        DecodedTx decoded = adapter.txDecoder().decodeSigned(raw);
        assertTrue(decoded.signatureValid(), "BTC 签名必须可验证");
        assertEquals(from, decoded.fromAddress());
        assertEquals(to, decoded.toAddress());
        assertEquals(BigInteger.valueOf(120_000L), decoded.amount());
        assertEquals(BigInteger.valueOf(150_000L - 120_000L - Long.parseLong(unsigned.meta().get("fee"))),
                BigInteger.valueOf(Long.parseLong(unsigned.meta().get("change"))));
        assertEquals(new BigInteger(unsigned.meta().get("fee")), decoded.fee());

        // 篡改签名字节后必须验签失败
        byte[] tampered = raw.clone();
        tampered[tampered.length / 2] ^= 0x01;
        try {
            DecodedTx broken = adapter.txDecoder().decodeSigned(tampered);
            assertFalse(broken.signatureValid(), "篡改后的交易不应通过验签");
        } catch (RuntimeException expected) {
            // 结构被破坏时直接抛错同样可接受
        }
    }

    @Test
    void btcUnsignedDecodeMatchesIntent() {
        BigInteger privateKey = randomScalar(Secp256k1.N);
        byte[] publicKey = Secp256k1.publicKey(Bytes.to32(privateKey), true);
        Map<String, BigInteger> prevouts = new HashMap<>();
        prevouts.put("cc".repeat(32) + ":0", BigInteger.valueOf(500_000L));

        BtcAdapter adapter = new BtcAdapter(new BtcFeeEstimator(10),
                BtcTxDecoder.fixedPrevouts(prevouts), true);
        String from = adapter.addressCodec().deriveFromPublicKey(publicKey);
        String to = adapter.addressCodec().deriveFromPublicKey(
                Secp256k1.publicKey(Bytes.to32(randomScalar(Secp256k1.N)), true));

        TransferRequest request = new TransferRequest(Chain.BTC, "BTC", from, to,
                BigInteger.valueOf(200_000L), BigInteger.valueOf(100_000L), null,
                null, 8, null, null,
                List.of(new UtxoRef("cc".repeat(32), 0, BigInteger.valueOf(500_000L), from)),
                publicKey);

        UnsignedTx unsigned = adapter.txBuilder().build(request);
        DecodedTx decoded = adapter.txDecoder().decodeUnsigned(unsigned.payload());
        assertEquals(from, decoded.fromAddress());
        assertEquals(to, decoded.toAddress());
        assertEquals(BigInteger.valueOf(200_000L), decoded.amount());
        assertFalse(decoded.signatureValid());
        assertTrue(decoded.meta().containsKey("unsigned_txid"));
    }

    // ---------------------------------------------------------------- EVM

    @Test
    void evmNativeEip1559RoundTrip() {
        BigInteger privateKey = randomScalar(Secp256k1.N);
        byte[] publicKey = Secp256k1.publicKey(Bytes.to32(privateKey), true);
        EvmAdapter adapter = new EvmAdapter(1, "ETH");

        String from = adapter.addressCodec().deriveFromPublicKey(publicKey);
        String to = "0x" + "11".repeat(20);
        BigInteger amount = new BigInteger("1000000000000000000");
        BigInteger feeLimit = BigInteger.valueOf(21_000).multiply(BigInteger.valueOf(20_000_000_000L));

        TransferRequest request = new TransferRequest(Chain.ETH, "ETH", from, to, amount, feeLimit,
                7L, null, 18, null, null, List.of(), publicKey);

        UnsignedTx unsigned = adapter.txBuilder().build(request);
        byte[] signingHash = unsigned.signPayloads().get(0);

        DecodedTx unsignedDecoded = adapter.txDecoder().decodeUnsigned(unsigned.payload());
        assertEquals(to, unsignedDecoded.toAddress());
        assertEquals(amount, unsignedDecoded.amount());
        assertEquals(7L, unsignedDecoded.nonce());
        assertEquals(1L, unsignedDecoded.chainId());
        assertFalse(unsignedDecoded.signatureValid());

        byte[] signature = Secp256k1.sign(Bytes.to32(privateKey), signingHash);
        byte[] raw = adapter.txBuilder().assemble(unsigned, List.of(signature));

        DecodedTx decoded = adapter.txDecoder().decodeSigned(raw);
        assertTrue(decoded.signatureValid(), "EVM 签名必须可恢复出发送方");
        assertEquals(from, decoded.fromAddress());
        assertEquals(to, decoded.toAddress());
        assertEquals(amount, decoded.amount());
        assertEquals(7L, decoded.nonce());
    }

    @Test
    void evmErc20TransferRoundTrip() {
        BigInteger privateKey = randomScalar(Secp256k1.N);
        byte[] publicKey = Secp256k1.publicKey(Bytes.to32(privateKey), true);
        EvmAdapter adapter = new EvmAdapter(1, "ETH");

        String from = adapter.addressCodec().deriveFromPublicKey(publicKey);
        String contract = "0xdAC17F958D2ee523a2206206994597C13D831ec7";
        String recipient = "0x" + "22".repeat(20);
        BigInteger amount = BigInteger.valueOf(1_500_000L);
        BigInteger feeLimit = BigInteger.valueOf(65_000).multiply(BigInteger.valueOf(20_000_000_000L));

        TransferRequest request = new TransferRequest(Chain.ETH, "USDT", from, recipient, amount, feeLimit,
                3L, contract, 6, null, null, List.of(), publicKey);

        UnsignedTx unsigned = adapter.txBuilder().build(request);
        byte[] raw = adapter.txBuilder().assemble(unsigned,
                List.of(Secp256k1.sign(Bytes.to32(privateKey), unsigned.signPayloads().get(0))));

        DecodedTx decoded = adapter.txDecoder().decodeSigned(raw);
        assertTrue(decoded.signatureValid());
        assertEquals(from, decoded.fromAddress());
        assertEquals(recipient, decoded.toAddress());
        assertEquals(amount, decoded.amount());
        assertEquals(contract.toLowerCase(), decoded.contractAddress().toLowerCase());
    }

    // ---------------------------------------------------------------- SOL

    @Test
    void solNativeVersionedV0RoundTrip() {
        byte[] seed = randomScalar32();
        byte[] publicKey = new byte[32];
        Ed25519.generatePublicKey(seed, 0, publicKey, 0);

        SolAdapter adapter = new SolAdapter();
        String from = adapter.addressCodec().deriveFromPublicKey(publicKey);
        byte[] toKey = randomScalar32();
        String to = Base58.encode(toKey);
        byte[] blockhash = randomScalar32();
        BigInteger amount = BigInteger.valueOf(123_456_789L);

        TransferRequest request = new TransferRequest(Chain.SOL, "SOL", from, to, amount,
                BigInteger.valueOf(10_000L), null, null, 9, null, Base58.encode(blockhash),
                List.of(), publicKey);

        UnsignedTx unsigned = adapter.txBuilder().build(request);
        assertEquals("VERSIONED_V0", unsigned.format());

        DecodedTx unsignedDecoded = adapter.txDecoder().decodeUnsigned(unsigned.payload());
        assertEquals(from, unsignedDecoded.fromAddress());
        assertEquals(to, unsignedDecoded.toAddress());
        assertEquals(amount, unsignedDecoded.amount());

        byte[] signature = Ed25519Ops.sign(seed, publicKey, unsigned.signPayloads().get(0));
        byte[] raw = adapter.txBuilder().assemble(unsigned, List.of(signature));

        DecodedTx decoded = adapter.txDecoder().decodeSigned(raw);
        assertTrue(decoded.signatureValid(), "SOL 签名必须可验证");
        assertEquals(from, decoded.fromAddress());
        assertEquals(to, decoded.toAddress());
        assertEquals(amount, decoded.amount());
        assertTrue(decoded.meta().get("recent_blockhash").equals(Base58.encode(blockhash)));
    }

    @Test
    void solSplTransferUsesAssociatedTokenAccount() {
        byte[] seed = randomScalar32();
        byte[] publicKey = new byte[32];
        Ed25519.generatePublicKey(seed, 0, publicKey, 0);

        SolAdapter adapter = new SolAdapter();
        String from = adapter.addressCodec().deriveFromPublicKey(publicKey);
        String to = Base58.encode(randomScalar32());
        String mint = "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB";

        TransferRequest request = new TransferRequest(Chain.SOL, "USDT", from, to,
                BigInteger.valueOf(2_000_000L), BigInteger.valueOf(10_000L), null,
                mint, 6, null, Base58.encode(randomScalar32()), List.of(), publicKey);

        UnsignedTx unsigned = adapter.txBuilder().build(request);
        byte[] raw = adapter.txBuilder().assemble(unsigned,
                List.of(Ed25519Ops.sign(seed, publicKey, unsigned.signPayloads().get(0))));

        DecodedTx decoded = adapter.txDecoder().decodeSigned(raw);
        assertTrue(decoded.signatureValid());
        assertEquals(from, decoded.fromAddress());
        assertEquals(SolPrograms.associatedTokenAccount(to, mint), decoded.toAddress());
        assertEquals(BigInteger.valueOf(2_000_000L), decoded.amount());
    }

    @Test
    void solMessageSerializationIsStable() {
        byte[] seed = randomScalar32();
        byte[] publicKey = new byte[32];
        Ed25519.generatePublicKey(seed, 0, publicKey, 0);
        SolAdapter adapter = new SolAdapter();
        String from = adapter.addressCodec().deriveFromPublicKey(publicKey);

        TransferRequest request = new TransferRequest(Chain.SOL, "SOL", from, Base58.encode(randomScalar32()),
                BigInteger.valueOf(1L), BigInteger.valueOf(10_000L), null, null, 9, null,
                Base58.encode(randomScalar32()), List.of(), publicKey);

        UnsignedTx unsigned = adapter.txBuilder().build(request);
        byte[] first = unsigned.payload();
        byte[] second = adapter.txBuilder().build(request).payload();
        assertEquals(Hex.of(first), Hex.of(second), "同一请求必须产出确定性字节");
        assertEquals(0x80, first[0] & 0xFF, "v0 消息必须以 0x80 版本前缀开始");
    }

    // ---------------------------------------------------------------- helpers

    private static BigInteger randomScalar(BigInteger order) {
        return new BigInteger(256, RANDOM).mod(order.subtract(BigInteger.ONE)).add(BigInteger.ONE);
    }

    private static byte[] randomScalar32() {
        byte[] out = new byte[32];
        RANDOM.nextBytes(out);
        return out;
    }

    /** 测试内部使用的十六进制输出 */
    private static final class Hex {
        private static String of(byte[] data) {
            return com.cex.custody.core.Hashing.hex(data);
        }
    }
}