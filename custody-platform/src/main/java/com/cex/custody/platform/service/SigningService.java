package com.cex.custody.platform.service;

import com.cex.custody.chains.ChainRegistry;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.Ids;
import com.cex.custody.core.chain.ChainAdapter;
import com.cex.custody.core.chain.DecodedTx;
import com.cex.custody.core.chain.TransferRequest;
import com.cex.custody.core.chain.UnsignedTx;
import com.cex.custody.platform.domain.ChainResource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 签名编排：构建 -> 独立解码 -> 意图比对 -> 策略 -> 一次性授权 -> MPC 签名 -> 组装。
 *
 * 授权与摘要强绑定：授权签发时记录 digest，签名前再次比对，
 * 防止「同一授权被用于另一笔交易」的替换攻击。
 */
public final class SigningService {

    public record SignedResult(UnsignedTx unsigned, byte[] rawTx, String txHash,
                               String digest, String authorizationId) {
    }

    private static final long AUTHORIZATION_TTL_MILLIS = 5 * 60 * 1000L;

    private final ChainRegistry registry;
    private final KeyService keyService;
    private final PolicyEngine policy;
    private final Map<String, ChainResource.Authorization> authorizations = new ConcurrentHashMap<>();
    private final AtomicLong authSeq = new AtomicLong();

    public SigningService(ChainRegistry registry, KeyService keyService, PolicyEngine policy) {
        this.registry = registry;
        this.keyService = keyService;
        this.policy = policy;
    }

    public SignedResult sign(String walletId, String keySetId, TransferRequest request,
                             String bizType, String bizId) {
        ChainAdapter adapter = registry.get(request.chain());

        // 1. 构建未签名交易
        UnsignedTx unsigned = adapter.txBuilder().build(request);

        // 2. 独立解码并与业务意图比对
        DecodedTx decoded = adapter.txDecoder().decodeUnsigned(unsigned.payload());
        TransferVerifier.verify(adapter, request, decoded);

        // 3. 摘要 + 策略
        String digest = unsigned.txDigestHex();
        policy.checkSigning(walletId, digest);

        // 4. 一次性授权
        ChainResource.Authorization authorization = issue(walletId, digest);

        // 5. MPC 阈值签名
        List<byte[]> signatures = keyService.sign(keySetId, unsigned.signPayloads());

        // 6. 消费授权（一次性），并再次校验摘要
        consume(authorization, walletId, digest);

        // 7. 组装并独立验证已签名交易
        byte[] rawTx = adapter.txBuilder().assemble(unsigned, signatures);
        DecodedTx signed = adapter.txDecoder().decodeSigned(rawTx);
        if (!signed.signatureValid()) {
            throw new CustodyException("SIGN_VERIFY_FAILED",
                    "组装后的交易未通过验签：" + bizType + "/" + bizId);
        }
        return new SignedResult(unsigned, rawTx, signed.txHash(), digest, authorization.authorizationId());
    }

    private ChainResource.Authorization issue(String walletId, String digest) {
        ChainResource.Authorization authorization = new ChainResource.Authorization(
                "AUTH-" + authSeq.incrementAndGet() + "-" + Ids.next("SIG"),
                walletId, digest, policy.version(),
                System.currentTimeMillis() + AUTHORIZATION_TTL_MILLIS, false);
        authorizations.put(authorization.authorizationId(), authorization);
        return authorization;
    }

    private void consume(ChainResource.Authorization authorization, String walletId, String digest) {
        ChainResource.Authorization current = authorizations.get(authorization.authorizationId());
        if (current == null || current.used()) {
            throw new CustodyException("SIGN_AUTH_USED", "签名授权不存在或已被使用");
        }
        if (!current.usable(digest, walletId, System.currentTimeMillis())) {
            throw new CustodyException("SIGN_AUTH_INVALID",
                    "签名授权与当前交易不匹配（摘要/钱包/有效期任一不符）");
        }
        authorizations.put(current.authorizationId(), new ChainResource.Authorization(
                current.authorizationId(), current.walletId(), current.transactionDigest(),
                current.policyVersion(), current.expiresAtMillis(), true));
    }

    public int authorizationCount() {
        return authorizations.size();
    }
}