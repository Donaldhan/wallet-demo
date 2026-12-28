package com.cex.custody.mpc;

import com.cex.custody.core.CustodyException;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.crypto.ec.CustomNamedCurves;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECPublicKeyParameters;
import org.bouncycastle.crypto.signers.ECDSASigner;
import org.bouncycastle.math.ec.rfc8032.Ed25519;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MPC 协议闭环测试。
 * 关键断言：阈值签名的产物能被标准验签器接受（而不是只被自家代码接受）。
 */
class MpcProtocolTest {

    private static final SecureRandom RANDOM = new SecureRandom();

    // ------------------------------------------------------------ DKG

    @Test
    void dkgSecp256k1SharesAreVerifiable() {
        DkgCoordinator.DkgResult result = DkgCoordinator.run(
                Secp256k1Group.INSTANCE, "ks-test-1", 2, 3, RANDOM);

        assertEquals(3, result.shares().size());
        assertEquals("secp256k1", result.shares().get(0).curve());
        assertFalse(Secp256k1Group.INSTANCE.isIdentity(result.publicKey()));

        for (KeyShare share : result.shares()) {
            assertTrue(FeldmanVss.verify(Secp256k1Group.INSTANCE, share.commitments(),
                    share.participantId(), share.secretShare()));
        }

        // 公钥必须等于 Σ λ_i·x_i
        List<Integer> ids = List.of(1, 2);
        BigInteger q = Secp256k1Group.INSTANCE.order();
        BigInteger secret = BigInteger.ZERO;
        for (int id : ids) {
            BigInteger lambda = FeldmanVss.lagrangeCoefficient(q, ids, id);
            secret = secret.add(lambda.multiply(secretOf(result.shares(), id))).mod(q);
        }
        assertTrue(java.util.Arrays.equals(Secp256k1Group.INSTANCE.mulG(secret), result.publicKey()),
                "拉格朗日重构出的私钥必须与 DKG 公钥对应");
    }

    @Test
    void dkgRejectsInvalidThreshold() {
        assertThrows(CustodyException.class, () -> DkgCoordinator.run(
                Secp256k1Group.INSTANCE, "ks-test-bad", 4, 3, RANDOM));
    }

    // ------------------------------------------------------------ 阈值 ECDSA

    @Test
    void thresholdEcdsaSignatureVerifiesWithStandardVerifier() {
        DkgCoordinator.DkgResult result = DkgCoordinator.run(
                Secp256k1Group.INSTANCE, "ks-ecdsa", 2, 3, RANDOM);
        byte[] hash = randomBytes(32);

        ThresholdEcdsa.Signature signature = ThresholdEcdsa.sign(
                List.of(result.shares().get(0), result.shares().get(1)), hash, RANDOM);

        assertTrue(verifyEcdsa(result.publicKey(), hash, signature),
                "阈值 ECDSA 签名必须能通过标准 secp256k1 验签");
        assertEquals(64, signature.toBytes().length);
        assertTrue(signature.s().compareTo(Secp256k1Group.INSTANCE.order().shiftRight(1)) <= 0,
                "签名必须为 low-S");
    }

    @Test
    void thresholdEcdsaWorksWithAnyQualifiedSubset() {
        DkgCoordinator.DkgResult result = DkgCoordinator.run(
                Secp256k1Group.INSTANCE, "ks-ecdsa-subset", 2, 3, RANDOM);
        byte[] hash = randomBytes(32);

        ThresholdEcdsa.Signature fromFirst = ThresholdEcdsa.sign(
                List.of(result.shares().get(0), result.shares().get(1)), hash, RANDOM);
        ThresholdEcdsa.Signature fromSecond = ThresholdEcdsa.sign(
                List.of(result.shares().get(1), result.shares().get(2)), hash, RANDOM);

        assertTrue(verifyEcdsa(result.publicKey(), hash, fromFirst));
        assertTrue(verifyEcdsa(result.publicKey(), hash, fromSecond));
    }

    @Test
    void thresholdEcdsaRejectsSubsetBelowThreshold() {
        DkgCoordinator.DkgResult result = DkgCoordinator.run(
                Secp256k1Group.INSTANCE, "ks-ecdsa-small", 2, 3, RANDOM);
        assertThrows(CustodyException.class, () -> ThresholdEcdsa.sign(
                List.of(result.shares().get(0)), randomBytes(32), RANDOM));
    }

    // ------------------------------------------------------------ FROST Ed25519

    @Test
    void frostSignatureIsStandardEd25519() {
        DkgCoordinator.DkgResult result = DkgCoordinator.run(
                Ed25519Group.INSTANCE, "ks-ed25519", 2, 3, RANDOM);
        byte[] message = "threshold-ed25519-message".getBytes();

        FrostEd25519.Signature signature = FrostEd25519.sign(
                List.of(result.shares().get(0), result.shares().get(1)), message, RANDOM);

        assertTrue(Ed25519.verify(signature.bytes(), 0, result.publicKey(), 0,
                        message, 0, message.length),
                "FROST 签名必须能通过 BouncyCastle 的标准 ed25519 验签");
        assertTrue(FrostEd25519.verify(result.publicKey(), message, signature.bytes()));
    }

    @Test
    void frostRejectsTamperedMessage() {
        DkgCoordinator.DkgResult result = DkgCoordinator.run(
                Ed25519Group.INSTANCE, "ks-ed25519-tamper", 2, 3, RANDOM);
        byte[] message = "original".getBytes();
        FrostEd25519.Signature signature = FrostEd25519.sign(
                List.of(result.shares().get(0), result.shares().get(2)), message, RANDOM);

        assertFalse(FrostEd25519.verify(result.publicKey(), "tampered".getBytes(), signature.bytes()));
    }

    // ------------------------------------------------------------ 分片刷新

    @Test
    void refreshKeepsPublicKeyAndInvalidatesMixedShares() {
        DkgCoordinator.DkgResult original = DkgCoordinator.run(
                Secp256k1Group.INSTANCE, "ks-refresh", 2, 3, RANDOM);
        List<KeyShare> refreshed = ShareRefresh.refresh(Secp256k1Group.INSTANCE, original.shares(), RANDOM);

        assertEquals(3, refreshed.size());
        for (KeyShare share : refreshed) {
            assertTrue(java.util.Arrays.equals(original.publicKey(), share.publicKey()),
                    "刷新不得改变公钥");
            assertFalse(original.shares().get(share.participantId() - 1).secretShare()
                    .equals(share.secretShare()), "刷新必须更换分片值");
        }

        byte[] hash = randomBytes(32);
        ThresholdEcdsa.Signature valid = ThresholdEcdsa.sign(
                List.of(refreshed.get(0), refreshed.get(1)), hash, RANDOM);
        assertTrue(verifyEcdsa(original.publicKey(), hash, valid), "刷新后的分片必须能正常签名");

        // 新旧分片混用：签名不再有效（或协议直接拒绝）
        try {
            ThresholdEcdsa.Signature mixed = ThresholdEcdsa.sign(
                    List.of(original.shares().get(0), refreshed.get(1)), hash, RANDOM);
            assertFalse(verifyEcdsa(original.publicKey(), hash, mixed),
                    "旧分片与新分片混用必须产出无效签名");
        } catch (CustodyException expected) {
            assertNotNull(expected.code());
        }
    }

    // ------------------------------------------------------------ Paillier / MtA / HSM

    @Test
    void paillierIsAdditivelyHomomorphic() {
        Paillier.PrivateKey key = Paillier.generate(1024, RANDOM);
        BigInteger a = BigInteger.valueOf(123456789L);
        BigInteger b = BigInteger.valueOf(987654321L);
        BigInteger encryptedSum = Paillier.add(key.publicKey(),
                Paillier.encrypt(key.publicKey(), a, RANDOM),
                Paillier.encrypt(key.publicKey(), b, RANDOM));
        assertEquals(a.add(b), Paillier.decrypt(key, encryptedSum));

        BigInteger scaled = Paillier.multiply(key.publicKey(),
                Paillier.encrypt(key.publicKey(), a, RANDOM), BigInteger.valueOf(7));
        assertEquals(a.multiply(BigInteger.valueOf(7)), Paillier.decrypt(key, scaled));
    }

    @Test
    void mtaSplitsProductAdditively() {
        Paillier.PrivateKey receiver = Paillier.generate(1024, RANDOM);
        BigInteger q = BigInteger.valueOf(2).pow(256).subtract(BigInteger.valueOf(189));
        BigInteger a = new BigInteger(200, RANDOM).mod(q);
        BigInteger b = new BigInteger(200, RANDOM).mod(q);

        Mta.Result result = Mta.run(a, b, receiver, q, RANDOM);
        assertTrue(result.consistent(a, b), "α + β 必须精确等于 a·b");
        assertFalse(result.alpha().equals(a.multiply(b)), "发送方不应直接得到完整乘积");
    }

    @Test
    void hsmSealsShareAndBindsToKeySet() {
        SoftwareHsm hsm = SoftwareHsm.fromPassphrase("demo-passphrase",
                "cex-custody-salt".getBytes(), 4096);
        KeyShare share = new KeyShare("ks-hsm", 2, 2, 3, "secp256k1",
                BigInteger.valueOf(42), new byte[]{0x02, 0x01}, List.of());

        String sealed = hsm.sealShare(share);
        KeyShare opened = hsm.openShare(sealed, "ks-hsm", 2);
        assertEquals(share.secretShare(), opened.secretShare());
        assertEquals(share.threshold(), opened.threshold());

        assertThrows(CustodyException.class, () -> hsm.openShare(sealed, "ks-other", 2),
                "密文绑定密钥集，跨密钥集解密必须失败");
    }

    // ------------------------------------------------------------ helpers

    private static boolean verifyEcdsa(byte[] publicKey, byte[] hash, ThresholdEcdsa.Signature signature) {
        X9ECParameters curve = CustomNamedCurves.getByName("secp256k1");
        ECDomainParameters domain = new ECDomainParameters(
                curve.getCurve(), curve.getG(), curve.getN(), curve.getH());
        ECDSASigner verifier = new ECDSASigner();
        verifier.init(false, new ECPublicKeyParameters(curve.getCurve().decodePoint(publicKey), domain));
        return verifier.verifySignature(hash, signature.r(), signature.s());
    }

    private static BigInteger secretOf(List<KeyShare> shares, int id) {
        for (KeyShare share : shares) {
            if (share.participantId() == id) {
                return share.secretShare();
            }
        }
        throw new IllegalStateException("缺少分片 " + id);
    }

    private static byte[] randomBytes(int length) {
        byte[] out = new byte[length];
        RANDOM.nextBytes(out);
        return out;
    }
}