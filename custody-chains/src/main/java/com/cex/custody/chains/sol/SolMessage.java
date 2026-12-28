package com.cex.custody.chains.sol;

import com.cex.custody.chains.Base58;
import com.cex.custody.chains.Bytes;
import com.cex.custody.core.CustodyException;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Solana Versioned Transaction（v0）消息编解码。
 *
 * 序列化格式（版本字节 0x80 表示 v0）：
 *   0x80 | numRequiredSignatures | numReadonlySigned | numReadonlyUnsigned
 *        | shortvec(accountKeys) | recentBlockhash
 *        | shortvec(instructions) | shortvec(addressTableLookups)
 *
 * 说明：solana 生态的 Java 客户端（solanaj）不支持 v0，因此这里按链上格式自实现，
 * 并由 unit test 用「构建 -> 序列化 -> 解析 -> 再序列化」的字节等价性来保证正确性。
 */
public record SolMessage(
        int numRequiredSignatures,
        int numReadonlySigned,
        int numReadonlyUnsigned,
        List<byte[]> accountKeys,
        byte[] recentBlockhash,
        List<SolInstruction> instructions,
        List<SolLookup> lookups) {

    public record SolInstruction(int programIdIndex, List<Integer> accounts, byte[] data) {
    }

    /** 地址表查找：v0 特性的核心，托管场景默认不使用 */
    public record SolLookup(byte[] accountKey, List<Integer> writableIndexes, List<Integer> readonlyIndexes) {
    }

    public static final int VERSION_PREFIX = 0x80;

    public SolMessage {
        accountKeys = List.copyOf(accountKeys);
        instructions = List.copyOf(instructions);
        lookups = List.copyOf(lookups);
    }

    public byte[] serialize() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(VERSION_PREFIX);
        out.write(numRequiredSignatures);
        out.write(numReadonlySigned);
        out.write(numReadonlyUnsigned);
        out.writeBytes(Bytes.shortVec(accountKeys.size()));
        for (byte[] key : accountKeys) {
            out.writeBytes(key);
        }
        out.writeBytes(recentBlockhash);
        out.writeBytes(Bytes.shortVec(instructions.size()));
        for (SolInstruction instruction : instructions) {
            out.write(instruction.programIdIndex());
            out.writeBytes(Bytes.shortVec(instruction.accounts().size()));
            for (Integer index : instruction.accounts()) {
                out.write(index);
            }
            out.writeBytes(Bytes.shortVec(instruction.data().length));
            out.writeBytes(instruction.data());
        }
        out.writeBytes(Bytes.shortVec(lookups.size()));
        for (SolLookup lookup : lookups) {
            out.writeBytes(lookup.accountKey());
            out.writeBytes(Bytes.shortVec(lookup.writableIndexes().size()));
            for (Integer index : lookup.writableIndexes()) {
                out.write(index);
            }
            out.writeBytes(Bytes.shortVec(lookup.readonlyIndexes().size()));
            for (Integer index : lookup.readonlyIndexes()) {
                out.write(index);
            }
        }
        return out.toByteArray();
    }

    public static SolMessage parse(byte[] raw) {
        Bytes.Reader reader = new Bytes.Reader(raw);
        int prefix = reader.u8();
        if (prefix != VERSION_PREFIX) {
            throw new CustodyException("DECODE_INVALID",
                    "只支持 v0 消息，实际版本前缀 0x" + Integer.toHexString(prefix));
        }
        int required = reader.u8();
        int readonlySigned = reader.u8();
        int readonlyUnsigned = reader.u8();

        int keyCount = reader.shortVec();
        List<byte[]> keys = new ArrayList<>(keyCount);
        for (int i = 0; i < keyCount; i++) {
            keys.add(reader.take(32));
        }
        byte[] blockhash = reader.take(32);

        int instructionCount = reader.shortVec();
        List<SolInstruction> instructions = new ArrayList<>(instructionCount);
        for (int i = 0; i < instructionCount; i++) {
            int programIdIndex = reader.u8();
            int accountCount = reader.shortVec();
            List<Integer> accounts = new ArrayList<>(accountCount);
            for (int k = 0; k < accountCount; k++) {
                accounts.add(reader.u8());
            }
            int dataLen = reader.shortVec();
            instructions.add(new SolInstruction(programIdIndex, accounts, reader.take(dataLen)));
        }

        int lookupCount = reader.shortVec();
        List<SolLookup> lookups = new ArrayList<>(lookupCount);
        for (int i = 0; i < lookupCount; i++) {
            byte[] key = reader.take(32);
            int writableCount = reader.shortVec();
            List<Integer> writable = new ArrayList<>(writableCount);
            for (int k = 0; k < writableCount; k++) {
                writable.add(reader.u8());
            }
            int readonlyCount = reader.shortVec();
            List<Integer> readonly = new ArrayList<>(readonlyCount);
            for (int k = 0; k < readonlyCount; k++) {
                readonly.add(reader.u8());
            }
            lookups.add(new SolLookup(key, writable, readonly));
        }
        if (reader.hasMore()) {
            throw new CustodyException("DECODE_INVALID", "v0 消息尾部存在多余字节");
        }
        return new SolMessage(required, readonlySigned, readonlyUnsigned, keys, blockhash, instructions, lookups);
    }

    public String accountKeyBase58(int index) {
        return Base58.encode(accountKeys.get(index));
    }
}