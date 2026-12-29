package com.cex.custody.chains.rpc;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * Solana 交易指令解析：顶层指令 + CPI 产生的内部指令。
 *
 * 只识别两类真正表达转账的指令：
 *   - System Program：transfer / transferWithSeed（原生 SOL）
 *   - Token / Token-2022：transfer / transferChecked（SPL）
 *
 * 余额变化（{@link SolTokenBalanceParser}）与指令是两层事实：
 * 指令回答「执行了什么转账」，余额回答「账户实际变了多少」，两者不能互相替代。
 */
final class SolTransactionParser {

    static final String SYSTEM_PROGRAM = "11111111111111111111111111111111";
    static final String TOKEN_PROGRAM = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA";
    static final String TOKEN_2022_PROGRAM = "TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb";

    /**
     * @param path      outer 或 inner[&lt;外层指令下标&gt;]，保留调用层级
     * @param source    付款方：SOL 为账户地址，SPL 为 token account 地址
     * @param destination 收款方：SOL 为账户地址，SPL 为 token account 地址
     * @param authority SPL 授权方（token account 的 owner 或 delegate）
     * @param mint      transferChecked 携带的 mint；普通 transfer 为 null，由余额变化补齐
     */
    record Transfer(int instructionIndex, String path, String programId, String type,
                    String source, String destination, String authority, String mint,
                    BigInteger amount) {

        boolean nativeSol() {
            return SYSTEM_PROGRAM.equals(programId);
        }

        boolean token() {
            return TOKEN_PROGRAM.equals(programId) || TOKEN_2022_PROGRAM.equals(programId);
        }
    }

    private SolTransactionParser() {
    }

    static List<Transfer> parse(JsonNode transactionEntry) {
        List<Transfer> transfers = new ArrayList<>();
        int[] sequence = {0};

        JsonNode transaction = transactionEntry.path("transaction");
        for (JsonNode instruction : transaction.path("message").path("instructions")) {
            add(instruction, "outer", transfers, sequence);
        }
        for (JsonNode inner : transactionEntry.path("meta").path("innerInstructions")) {
            String path = "inner[" + inner.path("index").asInt(0) + "]";
            for (JsonNode instruction : inner.path("instructions")) {
                add(instruction, path, transfers, sequence);
            }
        }
        return transfers;
    }

    private static void add(JsonNode instruction, String path, List<Transfer> transfers, int[] sequence) {
        JsonNode parsed = instruction.path("parsed");
        String type = parsed.path("type").asText("");
        String programId = programId(instruction);
        JsonNode info = parsed.path("info");

        if (SYSTEM_PROGRAM.equals(programId)) {
            if (!"transfer".equals(type) && !"transferWithSeed".equals(type)) {
                return;
            }
            BigInteger lamports = number(info.path("lamports"));
            addTransfer(transfers, sequence, path, programId, type, info.path("source").asText(null),
                    info.path("destination").asText(null), null, null, lamports);
            return;
        }
        if (TOKEN_PROGRAM.equals(programId) || TOKEN_2022_PROGRAM.equals(programId)) {
            if ("transfer".equals(type)) {
                addTransfer(transfers, sequence, path, programId, type, info.path("source").asText(null),
                        info.path("destination").asText(null), info.path("authority").asText(null),
                        null, number(info.path("amount")));
            } else if ("transferChecked".equals(type)) {
                addTransfer(transfers, sequence, path, programId, type, info.path("source").asText(null),
                        info.path("destination").asText(null), info.path("authority").asText(null),
                        info.path("mint").asText(null), number(info.path("tokenAmount").path("amount")));
            }
        }
    }

    private static void addTransfer(List<Transfer> transfers, int[] sequence, String path, String programId,
                                    String type, String source, String destination, String authority,
                                    String mint, BigInteger amount) {
        if (source == null || destination == null || amount == null || amount.signum() <= 0) {
            return;
        }
        transfers.add(new Transfer(sequence[0]++, path, programId, type, source, destination, authority,
                mint, amount));
    }

    private static String programId(JsonNode instruction) {
        String programId = instruction.path("programId").asText(null);
        if (programId != null && !programId.isBlank()) {
            return programId;
        }
        // 老节点只给 program 名称时做尽力映射；programId 才是权威字段
        String program = instruction.path("program").asText("");
        if ("system".equals(program)) {
            return SYSTEM_PROGRAM;
        }
        if ("spl-token".equals(program)) {
            return TOKEN_PROGRAM;
        }
        if ("spl-token-2022".equals(program)) {
            return TOKEN_2022_PROGRAM;
        }
        return program;
    }

    private static BigInteger number(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || node.asText().isBlank()) {
            return null;
        }
        try {
            return new BigInteger(node.asText());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}