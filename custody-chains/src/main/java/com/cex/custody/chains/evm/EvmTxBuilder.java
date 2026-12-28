package com.cex.custody.chains.evm;

import com.cex.custody.chains.Bytes;
import com.cex.custody.chains.Digests;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.SignatureScheme;
import com.cex.custody.core.chain.TransferRequest;
import com.cex.custody.core.chain.TxBuilder;
import com.cex.custody.core.chain.UnsignedTx;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * EIP-1559（type 0x02）交易构建。
 *
 * 未签名负载：0x02 || rlp([chainId, nonce, maxPriorityFeePerGas, maxFeePerGas,
 *                          gasLimit, to, value, data, accessList])
 * 签名摘要：keccak256(未签名负载)
 * 已签名交易：0x02 || rlp([...9 个字段, yParity, r, s])
 */
public final class EvmTxBuilder implements TxBuilder {

    public static final byte[] ERC20_TRANSFER_SELECTOR =
            com.cex.custody.core.Hashing.unhex("a9059cbb");
    private static final BigInteger ONE_GWEI = BigInteger.valueOf(1_000_000_000L);
    private static final BigInteger NATIVE_GAS_LIMIT = BigInteger.valueOf(21_000);
    private static final BigInteger TOKEN_GAS_LIMIT = BigInteger.valueOf(65_000);

    private final EvmAddressCodec codec;
    private final long chainId;

    public EvmTxBuilder(EvmAddressCodec codec, long chainId) {
        this.codec = codec;
        this.chainId = chainId;
    }

    @Override
    public UnsignedTx build(TransferRequest request) {
        if (request.nonce() == null || request.nonce() < 0) {
            throw new CustodyException("NONCE_REQUIRED", "EVM 交易必须携带 nonce");
        }
        if (request.feeLimit() == null || request.feeLimit().signum() <= 0) {
            throw new CustodyException("FEE_LIMIT_REQUIRED", "EVM 交易必须携带手续费上限");
        }
        if (!codec.isValid(request.toAddress())) {
            throw new CustodyException("ADDRESS_INVALID", "非法收款地址: " + request.toAddress());
        }

        boolean nativeAsset = request.isNativeAsset();
        BigInteger gasLimit = nativeAsset ? NATIVE_GAS_LIMIT : TOKEN_GAS_LIMIT;
        BigInteger maxFeePerGas = request.feeLimit().divide(gasLimit);
        if (maxFeePerGas.signum() <= 0) {
            throw new CustodyException("FEE_LIMIT_EXCEEDED",
                    "手续费上限 " + request.feeLimit() + " 不足以覆盖 gasLimit " + gasLimit);
        }
        BigInteger priority = maxFeePerGas.min(ONE_GWEI);

        String to = nativeAsset ? request.toAddress() : request.contractAddress();
        if (to == null || to.isBlank()) {
            throw new CustodyException("CONTRACT_REQUIRED", "Token 转账必须提供合约地址");
        }
        BigInteger value = nativeAsset ? request.amount() : BigInteger.ZERO;
        byte[] data = nativeAsset ? new byte[0] : erc20TransferData(request.toAddress(), request.amount());

        List<byte[]> items = new ArrayList<>(9);
        items.add(Rlp.encodeBigInteger(BigInteger.valueOf(chainId)));
        items.add(Rlp.encodeBigInteger(BigInteger.valueOf(request.nonce())));
        items.add(Rlp.encodeBigInteger(priority));
        items.add(Rlp.encodeBigInteger(maxFeePerGas));
        items.add(Rlp.encodeBigInteger(gasLimit));
        items.add(Rlp.encodeBytes(EvmAddressCodec.toBytes(to)));
        items.add(Rlp.encodeBigInteger(value));
        items.add(Rlp.encodeBytes(data));
        items.add(Rlp.encodeList(List.of()));

        byte[] payload = Bytes.concat(new byte[]{0x02}, Rlp.encodeList(items));
        byte[] signingHash = Digests.keccak256(payload);

        if (request.fromPublicKey() == null || request.fromPublicKey().length == 0) {
            throw new CustodyException("KEY_INVALID", "EVM 交易需要出金公钥以确定 yParity");
        }
        String signerAddress = codec.deriveFromPublicKey(request.fromPublicKey());
        if (!codec.normalize(signerAddress).equals(codec.normalize(request.fromAddress()))) {
            throw new CustodyException("KEY_MISMATCH",
                    "出金公钥派生地址 " + signerAddress + " 与请求地址 " + request.fromAddress() + " 不一致");
        }

        Map<String, String> meta = Map.of(
                "chain_id", String.valueOf(chainId),
                "nonce", String.valueOf(request.nonce()),
                "gas_limit", gasLimit.toString(),
                "max_fee_per_gas", maxFeePerGas.toString(),
                "max_priority_fee_per_gas", priority.toString(),
                "fee", gasLimit.multiply(maxFeePerGas).toString(),
                "signer_pubkey", com.cex.custody.core.Hashing.hex(request.fromPublicKey()),
                "tx_type", "EIP-1559");

        return new UnsignedTx(Chain.ETH, "EIP1559", payload, List.of(signingHash),
                SignatureScheme.ECDSA_SECP256K1, meta);
    }

    @Override
    public byte[] assemble(UnsignedTx unsigned, List<byte[]> signatures) {
        if (signatures.size() != 1) {
            throw new CustodyException("SIGN_COUNT_MISMATCH", "EVM 交易只需要一个签名");
        }
        String signerPubKeyHex = unsigned.meta().get("signer_pubkey");
        if (signerPubKeyHex == null) {
            throw new CustodyException("SIGN_INVALID", "未签名交易缺少签名者公钥");
        }
        byte[] signerPubKey = com.cex.custody.core.Hashing.unhex(signerPubKeyHex);
        byte[] sig = signatures.get(0);
        if (sig.length != 64) {
            throw new CustodyException("SIGN_INVALID", "EVM 签名必须为 64 字节 r||s");
        }
        byte[] payload = unsigned.payload();
        byte[] signingHash = Digests.keccak256(payload);
        int parity = com.cex.custody.chains.Secp256k1.yParity(signingHash, sig, signerPubKey);

        Rlp.Item decoded = Rlp.decode(Bytes.slice(payload, 1, payload.length));
        List<byte[]> items = new ArrayList<>();
        for (Rlp.Item item : decoded.list()) {
            items.add(Rlp.encodeItem(item));
        }
        BigInteger r = new BigInteger(1, Bytes.slice(sig, 0, 32));
        BigInteger s = new BigInteger(1, Bytes.slice(sig, 32, 64));
        items.add(Rlp.encodeBigInteger(BigInteger.valueOf(parity)));
        items.add(Rlp.encodeBigInteger(r));
        items.add(Rlp.encodeBigInteger(s));
        return Bytes.concat(new byte[]{0x02}, Rlp.encodeList(items));
    }

    /** ERC-20 transfer(address,uint256) 调用的 ABI 编码 */
    public static byte[] erc20TransferData(String toAddress, BigInteger amount) {
        return Bytes.concat(ERC20_TRANSFER_SELECTOR,
                EvmAddressCodec.pad32(EvmAddressCodec.toBytes(toAddress)),
                Bytes.to32(amount));
    }
}