package com.cex.custody.chains.rpc;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SPL Token 账户余额变化解析。
 *
 * 关键点：pre 与 post 必须取并集。只遍历 post 会漏掉「账户被关闭 / 余额清零」的负向变化，
 * 例如转出方把 token account 清空并关闭时，该账户在 postTokenBalances 中根本不存在。
 *
 * 注意：余额变化只是账户事实，不代表转账关系；付款方必须由指令解析确定。
 */
final class SolTokenBalanceParser {

    /**
     * @param accountIndex 账户在交易 accountKeys 中的下标
     * @param tokenAccount token account 地址（可能为空：节点未返回 accountKeys）
     * @param owner        token account 的所有者地址
     * @param mint         SPL mint 地址
     * @param before       交易前余额
     * @param after        交易后余额
     * @param delta        after - before
     */
    record TokenDelta(int accountIndex, String tokenAccount, String owner, String mint,
                      BigInteger before, BigInteger after, BigInteger delta) {
    }

    private SolTokenBalanceParser() {
    }

    static List<TokenDelta> parse(JsonNode transactionEntry) {
        JsonNode meta = transactionEntry.path("meta");
        if (!meta.isObject()) {
            return List.of();
        }
        Map<String, JsonNode> before = index(meta.path("preTokenBalances"));
        Map<String, JsonNode> after = index(meta.path("postTokenBalances"));

        Set<String> keys = new LinkedHashSet<>();
        keys.addAll(before.keySet());
        keys.addAll(after.keySet());

        List<String> accountKeys = accountKeys(transactionEntry);
        List<TokenDelta> deltas = new ArrayList<>();
        for (String key : keys) {
            JsonNode pre = before.get(key);
            JsonNode post = after.get(key);
            JsonNode source = post != null ? post : pre;

            String owner = text(source, "owner");
            String mint = text(source, "mint");
            if (owner == null || mint == null) {
                continue;
            }
            int accountIndex = source.path("accountIndex").asInt(-1);
            BigInteger beforeAmount = pre == null ? BigInteger.ZERO : amount(pre);
            BigInteger afterAmount = post == null ? BigInteger.ZERO : amount(post);
            BigInteger delta = afterAmount.subtract(beforeAmount);
            if (delta.signum() == 0) {
                continue;
            }
            deltas.add(new TokenDelta(accountIndex, lookup(accountKeys, accountIndex), owner, mint,
                    beforeAmount, afterAmount, delta));
        }
        return deltas;
    }

    private static Map<String, JsonNode> index(JsonNode balances) {
        Map<String, JsonNode> map = new LinkedHashMap<>();
        for (JsonNode balance : balances) {
            map.put(balance.path("accountIndex").asText() + "|" + text(balance, "mint"), balance);
        }
        return map;
    }

    /** jsonParsed 下 accountKeys 是对象数组，部分节点/编码会退化为字符串数组 */
    private static List<String> accountKeys(JsonNode transactionEntry) {
        List<String> keys = new ArrayList<>();
        for (JsonNode key : transactionEntry.path("transaction").path("message").path("accountKeys")) {
            keys.add(key.isObject() ? key.path("pubkey").asText(null) : key.asText(null));
        }
        return keys;
    }

    private static String lookup(List<String> keys, int index) {
        return index >= 0 && index < keys.size() ? keys.get(index) : null;
    }

    private static BigInteger amount(JsonNode balance) {
        JsonNode value = balance.path("uiTokenAmount").path("amount");
        return value.asText().isBlank() ? BigInteger.ZERO : new BigInteger(value.asText());
    }

    private static String text(JsonNode node, String field) {
        String value = node.path(field).asText(null);
        return value == null || value.isBlank() ? null : value;
    }
}