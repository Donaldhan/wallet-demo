package com.cex.custody.chains.sol;

import com.cex.custody.chains.Base58;
import com.cex.custody.chains.Bytes;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.SignatureScheme;
import com.cex.custody.core.chain.TransferRequest;
import com.cex.custody.core.chain.TxBuilder;
import com.cex.custody.core.chain.UnsignedTx;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

/**
 * Solana v0 交易构建器。
 *
 * 原生 SOL：accounts = [from, to, systemProgram]，指令 System.Transfer。
 * SPL 代币：accounts = [from, sourceATA, destATA, tokenProgram]，指令 Token.Transfer。
 * 说明：演示实现假设目标 ATA 已存在，不附带 CreateIdempotentATA 指令。
 */
public final class SolTxBuilder implements TxBuilder {

    private static final long LAMPORTS_PER_SIGNATURE = 5_000L;

    private final SolAddressCodec codec;

    public SolTxBuilder(SolAddressCodec codec) {
        this.codec = codec;
    }

    @Override
    public UnsignedTx build(TransferRequest request) {
        if (request.fromPublicKey() == null || request.fromPublicKey().length != 32) {
            throw new CustodyException("KEY_INVALID", "Solana 需要 32 字节 ed25519 公钥");
        }
        if (request.recentBlockhash() == null || request.recentBlockhash().isBlank()) {
            throw new CustodyException("BLOCKHASH_REQUIRED", "Solana 交易必须携带 recent blockhash");
        }
        if (!codec.isValid(request.toAddress())) {
            throw new CustodyException("ADDRESS_INVALID", "非法收款地址: " + request.toAddress());
        }

        String fromAddress = codec.deriveFromPublicKey(request.fromPublicKey());
        if (!fromAddress.equals(request.fromAddress())) {
            throw new CustodyException("KEY_MISMATCH",
                    "出金公钥派生地址 " + fromAddress + " 与请求地址 " + request.fromAddress() + " 不一致");
        }

        byte[] blockhash = SolPrograms.id(request.recentBlockhash());
        byte[] fromKey = request.fromPublicKey();
        byte[] toKey = SolPrograms.id(request.toAddress());
        boolean nativeAsset = request.isNativeAsset();

        SolMessage message;
        String destTokenAccount = null;
        String sourceTokenAccount = null;

        if (nativeAsset) {
            message = new SolMessage(1, 0, 1,
                    List.of(fromKey, toKey, SolPrograms.id(SolPrograms.SYSTEM_PROGRAM)),
                    blockhash,
                    List.of(new SolMessage.SolInstruction(2, List.of(0, 1),
                            SolPrograms.systemTransferData(request.amount().longValueExact()))),
                    List.of());
        } else {
            String mint = request.contractAddress();
            if (!SolPrograms.isValidAddress(mint)) {
                throw new CustodyException("CONTRACT_INVALID", "非法 SPL mint: " + mint);
            }
            sourceTokenAccount = SolPrograms.associatedTokenAccount(fromAddress, mint);
            destTokenAccount = SolPrograms.associatedTokenAccount(request.toAddress(), mint);
            message = new SolMessage(1, 0, 1,
                    List.of(fromKey,
                            SolPrograms.id(sourceTokenAccount),
                            SolPrograms.id(destTokenAccount),
                            SolPrograms.id(SolPrograms.TOKEN_PROGRAM)),
                    blockhash,
                    List.of(new SolMessage.SolInstruction(3, List.of(1, 2, 0),
                            SolPrograms.tokenTransferData(request.amount().longValueExact()))),
                    List.of());
        }

        BigInteger fee = BigInteger.valueOf(LAMPORTS_PER_SIGNATURE);
        if (request.feeLimit() != null && fee.compareTo(request.feeLimit()) > 0) {
            throw new CustodyException("FEE_LIMIT_EXCEEDED",
                    "Solana 手续费 " + fee + " 超过上限 " + request.feeLimit());
        }

        java.util.Map<String, String> meta = new java.util.HashMap<>();
        meta.put("recent_blockhash", request.recentBlockhash());
        meta.put("fee", fee.toString());
        meta.put("account_count", String.valueOf(message.accountKeys().size()));
        meta.put("transfer_kind", nativeAsset ? "SYSTEM" : "SPL");
        if (destTokenAccount != null) {
            meta.put("dest_token_account", destTokenAccount);
            meta.put("source_token_account", sourceTokenAccount);
        }

        byte[] payload = message.serialize();
        // Ed25519 直接对消息字节签名，不做哈希
        return new UnsignedTx(Chain.SOL, "VERSIONED_V0", payload, List.of(payload),
                SignatureScheme.EDDSA_ED25519, Map.copyOf(meta));
    }

    @Override
    public byte[] assemble(UnsignedTx unsigned, List<byte[]> signatures) {
        if (signatures.size() != 1) {
            throw new CustodyException("SIGN_COUNT_MISMATCH", "Solana 交易只需要一个签名");
        }
        SolMessage message = SolMessage.parse(unsigned.payload());
        byte[] signature = signatures.get(0);
        if (signature.length != 64) {
            throw new CustodyException("SIGN_INVALID", "Ed25519 签名必须为 64 字节");
        }
        return new SolTx(List.of(signature), message).serialize();
    }

    public static long feePerSignature() {
        return LAMPORTS_PER_SIGNATURE;
    }

    static String address(byte[] key) {
        return Base58.encode(key);
    }

    static byte[] u64(BigInteger value) {
        return Bytes.u64le(value);
    }
}