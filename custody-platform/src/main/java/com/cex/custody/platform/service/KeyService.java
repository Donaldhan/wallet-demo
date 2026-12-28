package com.cex.custody.platform.service;

import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.mpc.DkgCoordinator;
import com.cex.custody.mpc.Ed25519Group;
import com.cex.custody.mpc.FrostEd25519;
import com.cex.custody.mpc.Group;
import com.cex.custody.mpc.KeyShare;
import com.cex.custody.mpc.Secp256k1Group;
import com.cex.custody.mpc.SoftwareHsm;
import com.cex.custody.mpc.ThresholdEcdsa;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 密钥服务：DKG 生成密钥集、HSM 密封分片、按链路由到正确的阈值签名协议。
 *
 * 关键约束：私钥在内存中只以「分片集合」的形式短暂存在；
 * 落库/序列化的一律是 HSM 密封后的密文，对外只暴露公钥与签名结果。
 */
public final class KeyService {

    private final SoftwareHsm hsm;
    private final int threshold;
    private final int participants;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, String> curves = new LinkedHashMap<>();
    private final Map<String, byte[]> publicKeys = new LinkedHashMap<>();
    private final Map<String, List<String>> sealedShares = new LinkedHashMap<>();

    public KeyService(int threshold, int participants, String passphrase) {
        this.threshold = threshold;
        this.participants = participants;
        this.hsm = SoftwareHsm.fromPassphrase(passphrase,
                "cex-custody-hsm-salt".getBytes(java.nio.charset.StandardCharsets.UTF_8), 10_000);
    }

    /** 生成密钥集，返回聚合公钥（用于派生地址） */
    public synchronized byte[] provision(Chain chain, String keySetId) {
        if (publicKeys.containsKey(keySetId)) {
            return publicKeys.get(keySetId);
        }
        Group group = group(chain);
        DkgCoordinator.DkgResult result = DkgCoordinator.run(
                group, keySetId, threshold, participants, random);
        List<String> sealed = new ArrayList<>(participants);
        for (KeyShare share : result.shares()) {
            sealed.add(hsm.sealShare(share));
        }
        curves.put(keySetId, group.name());
        publicKeys.put(keySetId, result.publicKey());
        sealedShares.put(keySetId, sealed);
        return result.publicKey();
    }

    public synchronized byte[] publicKey(String keySetId) {
        byte[] publicKey = publicKeys.get(keySetId);
        if (publicKey == null) {
            throw new CustodyException("KEY_NOT_PROVISIONED", "密钥集不存在: " + keySetId);
        }
        return publicKey;
    }

    public synchronized int sealedShareCount(String keySetId) {
        return sealedShares.getOrDefault(keySetId, List.of()).size();
    }

    /**
     * 阈值签名。ECDSA 对每个签名负载各产出一个 64 字节签名；
     * Ed25519 只有一个负载（消息本身）。
     */
    public List<byte[]> sign(String keySetId, List<byte[]> signPayloads) {
        List<KeyShare> subset = loadSubset(keySetId);
        List<byte[]> signatures = new ArrayList<>(signPayloads.size());
        if ("ed25519".equals(curves.get(keySetId))) {
            if (signPayloads.size() != 1) {
                throw new CustodyException("SIGN_INVALID", "Ed25519 交易只能有一个签名负载");
            }
            signatures.add(FrostEd25519.sign(subset, signPayloads.get(0), random).bytes());
        } else {
            for (byte[] payload : signPayloads) {
                signatures.add(ThresholdEcdsa.sign(subset, payload, random).toBytes());
            }
        }
        return signatures;
    }

    /** 从 HSM 打开阈值个分片参与签名，其余分片保持密封 */
    private List<KeyShare> loadSubset(String keySetId) {
        List<String> sealed = sealedShares.get(keySetId);
        if (sealed == null) {
            throw new CustodyException("KEY_NOT_PROVISIONED", "密钥集不存在: " + keySetId);
        }
        String curve = curves.get(keySetId);
        List<KeyShare> subset = new ArrayList<>(threshold);
        for (int i = 0; i < threshold; i++) {
            KeyShare opened = hsm.openShare(sealed.get(i), keySetId, i + 1);
            subset.add(new KeyShare(keySetId, opened.participantId(), opened.threshold(),
                    opened.participants(), curve, opened.secretShare(), publicKeys.get(keySetId), List.of()));
        }
        return subset;
    }

    public static Group group(Chain chain) {
        return chain == Chain.SOL ? Ed25519Group.INSTANCE : Secp256k1Group.INSTANCE;
    }
}