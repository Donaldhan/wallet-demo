package com.cex.custody.mpc;

import com.cex.custody.core.CustodyException;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * 分片刷新（Proactive Secret Sharing）。
 *
 * 每个参与方分发一个常数项为 0 的多项式，把新分片加到旧分片上：
 *   x_j' = x_j + Σ_i f_i(j)，其中 Σ_i f_i(0) = 0 -> 公钥不变。
 * 刷新后旧分片无法再参与签名（旧分片与新分片之差不是有效分片）。
 */
public final class ShareRefresh {

    private ShareRefresh() {
    }

    public static List<KeyShare> refresh(Group group, List<KeyShare> current, SecureRandom random) {
        if (current.isEmpty()) {
            throw new CustodyException("MPC_CONFIG_INVALID", "没有可刷新的分片");
        }
        KeyShare sample = current.get(0);
        int threshold = sample.threshold();
        int participants = sample.participants();
        BigInteger q = group.order();
        byte[] publicKey = sample.publicKey();

        List<FeldmanVss.Deal> deals = new ArrayList<>(participants);
        for (int dealer = 1; dealer <= participants; dealer++) {
            deals.add(FeldmanVss.deal(group, dealer, threshold, participants, true, random));
        }

        List<byte[]> newCommitments = new ArrayList<>(threshold);
        for (int k = 0; k < threshold; k++) {
            if (k == 0) {
                newCommitments.add(publicKey);
                continue;
            }
            byte[] acc = sample.commitments().get(k);
            for (FeldmanVss.Deal deal : deals) {
                byte[] point = deal.commitments().get(k);
                if (!group.isIdentity(point)) {
                    acc = group.add(acc, point);
                }
            }
            newCommitments.add(acc);
        }

        List<KeyShare> refreshed = new ArrayList<>(current.size());
        for (KeyShare share : current) {
            BigInteger newSecret = share.secretShare();
            for (FeldmanVss.Deal deal : deals) {
                newSecret = newSecret.add(deal.shares().get(share.participantId()));
            }
            newSecret = newSecret.mod(q);
            if (!FeldmanVss.verify(group, newCommitments, share.participantId(), newSecret)) {
                throw new CustodyException("MPC_VSS_INVALID",
                        "刷新后分片校验失败，参与方 " + share.participantId());
            }
            refreshed.add(share.refreshed(newSecret, newCommitments));
        }
        return refreshed;
    }
}