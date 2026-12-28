package com.cex.custody.mpc;

import com.cex.custody.core.CustodyException;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * DKG 协调器：n 个参与方各自作为分发方运行一次 Feldman VSS，
 * 分片相加得到最终分片，公钥为各分发方常数项承诺之和。
 *
 * 私钥在所有时刻都不以完整形式存在。
 */
public final class DkgCoordinator {

    public record DkgResult(String keySetId, byte[] publicKey, List<byte[]> commitments, List<KeyShare> shares) {
    }

    private DkgCoordinator() {
    }

    public static DkgResult run(Group group, String keySetId, int threshold, int participants, SecureRandom random) {
        if (threshold < 1 || threshold > participants) {
            throw new CustodyException("MPC_CONFIG_INVALID",
                    "阈值配置非法：t=" + threshold + ", n=" + participants);
        }
        BigInteger q = group.order();
        List<FeldmanVss.Deal> deals = new ArrayList<>(participants);
        for (int dealer = 1; dealer <= participants; dealer++) {
            deals.add(FeldmanVss.deal(group, dealer, threshold, participants, false, random));
        }

        List<KeyShare> shares = new ArrayList<>(participants);
        for (int id = 1; id <= participants; id++) {
            BigInteger sum = BigInteger.ZERO;
            for (FeldmanVss.Deal deal : deals) {
                BigInteger partial = deal.shares().get(id);
                if (!FeldmanVss.verify(group, deal.commitments(), id, partial)) {
                    throw new CustodyException("MPC_VSS_INVALID",
                            "参与方 " + id + " 收到的分片未通过分发方 " + deal.dealerId() + " 的承诺校验");
                }
                sum = sum.add(partial);
            }
            sum = sum.mod(q);
            List<byte[]> combined = combineCommitments(group, deals);
            if (!FeldmanVss.verify(group, combined, id, sum)) {
                throw new CustodyException("MPC_VSS_INVALID", "聚合后的分片校验失败，参与方 " + id);
            }
            shares.add(new KeyShare(keySetId, id, threshold, participants, group.name(),
                    sum, combined.get(0), combined));
        }
        List<byte[]> combined = combineCommitments(group, deals);
        byte[] publicKey = combined.get(0);
        if (group.isIdentity(publicKey)) {
            throw new CustodyException("MPC_VSS_INVALID", "聚合公钥为单位元，DKG 失败");
        }
        return new DkgResult(keySetId, publicKey, combined, shares);
    }

    private static List<byte[]> combineCommitments(Group group, List<FeldmanVss.Deal> deals) {
        int threshold = deals.get(0).commitments().size();
        List<byte[]> combined = new ArrayList<>(threshold);
        for (int k = 0; k < threshold; k++) {
            byte[] acc = group.identity();
            for (FeldmanVss.Deal deal : deals) {
                byte[] point = deal.commitments().get(k);
                if (!group.isIdentity(point)) {
                    acc = group.add(acc, point);
                }
            }
            combined.add(acc);
        }
        return combined;
    }
}