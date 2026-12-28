package com.cex.custody.mpc;

import java.math.BigInteger;
import java.util.List;

/**
 * 单个参与方持有的密钥分片。secretShare 是 Shamir 分片值，
 * 生产环境必须由 HSM/加密机密封存储，禁止明文落库（见 SoftwareHsm）。
 */
public record KeyShare(
        String keySetId,
        int participantId,
        int threshold,
        int participants,
        String curve,
        BigInteger secretShare,
        byte[] publicKey,
        List<byte[]> commitments) {

    public KeyShare {
        commitments = List.copyOf(commitments);
    }

    public String algorithm() {
        return "ed25519".equals(curve) ? "EDDSA_ED25519" : "ECDSA_SECP256K1";
    }

    public KeyShare refreshed(BigInteger newShare, List<byte[]> newCommitments) {
        return new KeyShare(keySetId, participantId, threshold, participants, curve,
                newShare, publicKey, newCommitments);
    }

    @Override
    public String toString() {
        // 分片本身绝不进入日志
        return "KeyShare{keySet=" + keySetId + ", id=" + participantId + "/" + participants
                + ", t=" + threshold + ", curve=" + curve + "}";
    }
}