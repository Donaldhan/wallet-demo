package com.cex.custody.chains.sol;

import com.cex.custody.chains.Base58;
import com.cex.custody.chains.Bytes;
import com.cex.custody.chains.Digests;
import com.cex.custody.chains.Ed25519Ops;
import com.cex.custody.core.CustodyException;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Solana 程序地址与 PDA 派生。
 *
 * 关联代币账户（ATA）= PDA([owner, tokenProgram, mint], ataProgram)，
 * PDA 用 sha256(seeds || bump || programId || "ProgramDerivedAddress") 迭代 bump，
 * 直到结果不落在 ed25519 曲线上。
 */
public final class SolPrograms {

    public static final String SYSTEM_PROGRAM = "11111111111111111111111111111111";
    public static final String TOKEN_PROGRAM = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA";
    public static final String ATA_PROGRAM = "ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL";
    public static final String MEMO_PROGRAM = "MemoSq4gqABAXKb96qnH8TysNcWxMyWCqXgDLGmfcHr";

    /** System Program 指令序号：Transfer */
    public static final int SYSTEM_TRANSFER = 2;
    /** SPL Token 指令序号：Transfer */
    public static final int TOKEN_TRANSFER = 3;

    private static final byte[] PDA_MARKER = "ProgramDerivedAddress".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    private SolPrograms() {
    }

    public static byte[] id(String address) {
        byte[] decoded = Base58.decode(address);
        if (decoded.length != 32) {
            throw new CustodyException("ADDRESS_INVALID", "Solana 地址必须为 32 字节: " + address);
        }
        return decoded;
    }

    /** 系统转账指令数据：u32 指令号 + u64 lamports */
    public static byte[] systemTransferData(long lamports) {
        return Bytes.concat(Bytes.u32le(SYSTEM_TRANSFER), Bytes.u64le(lamports));
    }

    /** SPL 转账指令数据：u8 指令号 + u64 金额 */
    public static byte[] tokenTransferData(long amount) {
        return Bytes.concat(new byte[]{(byte) TOKEN_TRANSFER}, Bytes.u64le(amount));
    }

    /**
     * PDA 派生。
     *
     * @return 32 字节链上地址
     */
    public static byte[] createProgramAddress(List<byte[]> seeds, byte[] programId) {
        for (int bump = 255; bump >= 0; bump--) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            for (byte[] seed : seeds) {
                if (seed.length > 32) {
                    throw new CustodyException("PDA_INVALID", "PDA 种子长度不得超过 32 字节");
                }
                buffer.writeBytes(seed);
            }
            buffer.write(bump);
            buffer.writeBytes(programId);
            buffer.writeBytes(PDA_MARKER);
            byte[] hash = Digests.sha256(buffer.toByteArray());
            if (!Ed25519Ops.isOnCurve(hash)) {
                return hash;
            }
        }
        throw new CustodyException("PDA_INVALID", "无法派生 PDA：所有 bump 都落在曲线上");
    }

    /** 关联代币账户地址（base58） */
    public static String associatedTokenAccount(String owner, String mint) {
        List<byte[]> seeds = new ArrayList<>(3);
        seeds.add(id(owner));
        seeds.add(id(TOKEN_PROGRAM));
        seeds.add(id(mint));
        return Base58.encode(createProgramAddress(seeds, id(ATA_PROGRAM)));
    }

    /** 是否合法的 32 字节 base58 地址 */
    public static boolean isValidAddress(String address) {
        try {
            return address != null && Base58.decode(address).length == 32;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 账户元数据顺序：签名者可写 -> 可写 -> 只读 */
    public static boolean isProgram(String address, String program) {
        return program.equals(address);
    }
}