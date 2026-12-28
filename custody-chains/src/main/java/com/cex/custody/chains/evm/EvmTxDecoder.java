package com.cex.custody.chains.evm;

import com.cex.custody.chains.Bytes;
import com.cex.custody.chains.Digests;
import com.cex.custody.chains.Secp256k1;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.DecodedTx;
import com.cex.custody.core.chain.TxDecoder;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * EIP-1559 交易解码与验签。
 *
 * 已签名交易通过 ecrecover 还原发送方：先用 keccak(前 9 字段) 复原签名摘要，
 * 再用 (r,s,yParity) 反推公钥。还原失败即视为签名无效。
 */
public final class EvmTxDecoder implements TxDecoder {

    private final EvmAddressCodec codec;

    public EvmTxDecoder(EvmAddressCodec codec) {
        this.codec = codec;
    }

    @Override
    public DecodedTx decodeUnsigned(byte[] payload) {
        Rlp.Item root = parseTyped(payload);
        List<Rlp.Item> items = root.list();
        if (items.size() != 9) {
            throw new CustodyException("DECODE_INVALID", "EIP-1559 未签名负载必须为 9 个字段，实际 " + items.size());
        }
        return build(items, false, null);
    }

    @Override
    public DecodedTx decodeSigned(byte[] rawTx) {
        Rlp.Item root = parseTyped(rawTx);
        List<Rlp.Item> items = root.list();
        if (items.size() != 12) {
            throw new CustodyException("DECODE_INVALID", "EIP-1559 已签名交易必须为 12 个字段，实际 " + items.size());
        }
        List<byte[]> head = new java.util.ArrayList<>();
        for (int i = 0; i < 9; i++) {
            head.add(Rlp.encodeItem(items.get(i)));
        }
        byte[] signingHash = Digests.keccak256(
                Bytes.concat(new byte[]{0x02}, Rlp.encodeList(head)));
        BigInteger r = items.get(10).asBigInteger();
        BigInteger s = items.get(11).asBigInteger();
        int parity = items.get(9).asBigInteger().intValue();

        String from = null;
        boolean valid;
        try {
            byte[] sig = Bytes.concat(Bytes.to32(r), Bytes.to32(s));
            byte[] pubKey = Secp256k1.recoverPublicKey(signingHash, sig, parity);
            from = codec.deriveFromPublicKey(pubKey);
            valid = true;
        } catch (CustodyException e) {
            valid = false;
        }
        return build(items, valid, from);
    }

    private Rlp.Item parseTyped(byte[] data) {
        if (data.length < 2 || data[0] != 0x02) {
            throw new CustodyException("DECODE_INVALID", "只支持 EIP-1559（type 0x02）交易");
        }
        return Rlp.decode(Bytes.slice(data, 1, data.length));
    }

    private DecodedTx build(List<Rlp.Item> items, boolean signatureValid, String from) {
        long chainId = items.get(0).asBigInteger().longValueExact();
        BigInteger nonce = items.get(1).asBigInteger();
        BigInteger priority = items.get(2).asBigInteger();
        BigInteger maxFee = items.get(3).asBigInteger();
        BigInteger gasLimit = items.get(4).asBigInteger();
        byte[] toBytes = items.get(5).bytes();
        BigInteger value = items.get(6).asBigInteger();
        byte[] data = items.get(7).bytes();

        String txTo = toBytes.length == 20 ? EvmAddressCodec.checksum(toBytes) : null;
        String contractAddress = null;
        String recipient = txTo;
        BigInteger amount = value;

        // ERC-20 transfer(address,uint256)：to 是合约，收款方在 calldata 中
        if (data.length == 68 && Arrays.equals(Arrays.copyOfRange(data, 0, 4), EvmTxBuilder.ERC20_TRANSFER_SELECTOR)) {
            contractAddress = txTo;
            recipient = EvmAddressCodec.checksum(Arrays.copyOfRange(data, 16, 36));
            amount = new BigInteger(1, Arrays.copyOfRange(data, 36, 68));
        }

        Map<String, String> meta = new HashMap<>();
        meta.put("chain_id", String.valueOf(chainId));
        meta.put("gas_limit", gasLimit.toString());
        meta.put("max_fee_per_gas", maxFee.toString());
        meta.put("max_priority_fee_per_gas", priority.toString());
        meta.put("tx_type", "EIP-1559");
        meta.put("fee_basis", "gasLimit*maxFeePerGas(上限)");
        if (contractAddress != null) {
            meta.put("token_contract", contractAddress);
        }
        if (from == null) {
            meta.put("from_source", "ecrecover 不适用（未签名负载不携带发送方）");
        }

        String txHash = signatureValid
                ? "0x" + com.cex.custody.core.Hashing.hex(Digests.keccak256(
                        Bytes.concat(new byte[]{0x02}, Rlp.encodeList(encodeAll(items)))))
                : null;

        return new DecodedTx(Chain.ETH, "EIP1559", txHash, signatureValid,
                from, recipient, amount, gasLimit.multiply(maxFee),
                nonce.longValueExact(), chainId, contractAddress, null, meta);
    }

    private static List<byte[]> encodeAll(List<Rlp.Item> items) {
        List<byte[]> encoded = new java.util.ArrayList<>(items.size());
        for (Rlp.Item item : items) {
            encoded.add(Rlp.encodeItem(item));
        }
        return encoded;
    }
}