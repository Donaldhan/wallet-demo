package com.cex.custody.chains.sol;

import com.cex.custody.chains.Base58;
import com.cex.custody.chains.Bytes;
import com.cex.custody.chains.Ed25519Ops;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.DecodedTx;
import com.cex.custody.core.chain.TxDecoder;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Solana v0 交易解码与验签。
 *
 * 验签直接对消息字节做 ed25519 验证（账户表第 0 个键即付款方公钥）。
 * SPL 转账的可读收款方是目标 ATA，因此 toAddress 返回 ATA，
 * 由上层用 request.toAddress 派生 ATA 后比对，避免解码器需要额外信任输入。
 */
public final class SolTxDecoder implements TxDecoder {

    private final SolAddressCodec codec;

    public SolTxDecoder(SolAddressCodec codec) {
        this.codec = codec;
    }

    @Override
    public DecodedTx decodeUnsigned(byte[] payload) {
        SolMessage message = SolMessage.parse(payload);
        return build(message, null, false);
    }

    @Override
    public DecodedTx decodeSigned(byte[] rawTx) {
        SolTx tx = SolTx.parse(rawTx);
        byte[] messageBytes = tx.message().serialize();
        boolean valid = false;
        if (!tx.signatures().isEmpty() && !tx.message().accountKeys().isEmpty()) {
            valid = Ed25519Ops.verify(tx.message().accountKeys().get(0), messageBytes, tx.signatures().get(0));
        }
        return build(tx.message(), tx.signatureBase58(), valid);
    }

    private DecodedTx build(SolMessage message, String signatureBase58, boolean signatureValid) {
        Map<String, String> meta = new HashMap<>();
        meta.put("recent_blockhash", Base58.encode(message.recentBlockhash()));
        meta.put("account_count", String.valueOf(message.accountKeys().size()));
        meta.put("lookups", String.valueOf(message.lookups().size()));

        if (message.instructions().size() != 1) {
            throw new CustodyException("DECODE_INVALID",
                    "托管交易应只包含一条转账指令，实际 " + message.instructions().size());
        }
        SolMessage.SolInstruction instruction = message.instructions().get(0);
        String programId = Base58.encode(message.accountKeys().get(instruction.programIdIndex()));

        String from;
        String to;
        BigInteger amount;
        String contractAddress = null;

        if (SolPrograms.SYSTEM_PROGRAM.equals(programId)) {
            if (instruction.data().length != 12 || Bytes.readU32le(instruction.data(), 0) != SolPrograms.SYSTEM_TRANSFER) {
                throw new CustodyException("DECODE_INVALID", "非 System.Transfer 指令");
            }
            from = Base58.encode(message.accountKeys().get(instruction.accounts().get(0)));
            to = Base58.encode(message.accountKeys().get(instruction.accounts().get(1)));
            amount = BigInteger.valueOf(Bytes.readU64le(instruction.data(), 4));
            meta.put("transfer_kind", "SYSTEM");
        } else if (SolPrograms.TOKEN_PROGRAM.equals(programId)) {
            if (instruction.data().length != 9 || (instruction.data()[0] & 0xFF) != SolPrograms.TOKEN_TRANSFER) {
                throw new CustodyException("DECODE_INVALID", "非 Token.Transfer 指令");
            }
            // accounts = [sourceATA, destATA, owner]
            String sourceAta = Base58.encode(message.accountKeys().get(instruction.accounts().get(0)));
            String destAta = Base58.encode(message.accountKeys().get(instruction.accounts().get(1)));
            from = Base58.encode(message.accountKeys().get(instruction.accounts().get(2)));
            to = destAta;
            amount = BigInteger.valueOf(Bytes.readU64le(instruction.data(), 1));
            meta.put("transfer_kind", "SPL");
            meta.put("source_token_account", sourceAta);
            meta.put("dest_token_account", destAta);
            meta.put("recipient_ata", "true");
        } else {
            throw new CustodyException("DECODE_INVALID", "不支持的 Solana 程序: " + programId);
        }

        if (!signatureValid) {
            meta.put("verified", "false");
        }
        if (signatureBase58 != null) {
            meta.put("signature", signatureBase58);
        }
        return new DecodedTx(Chain.SOL, "VERSIONED_V0", signatureBase58, signatureValid,
                from, to, amount, BigInteger.valueOf(SolTxBuilder.feePerSignature()),
                null, null, contractAddress, null, meta);
    }

    /** 便于测试：确认消息字节与签名一一对应 */
    public static boolean verifyMessage(SolMessage message, byte[] signature, byte[] publicKey) {
        return Ed25519Ops.verify(publicKey, message.serialize(), signature);
    }
}