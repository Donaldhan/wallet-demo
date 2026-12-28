package com.cex.custody.mpc;

import com.cex.custody.core.CustodyException;
import com.cex.custody.core.Hashing;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

/**
 * 软件 HSM：用 AES-256-GCM 密封分片，模拟硬件安全模块的封装能力。
 *
 * 真实部署应为：分片只存在于 HSM 内部、外部只有句柄（key_participant.hsm_key_reference），
 * 签名运算在 HSM 内完成。本类用于让演示环境也能体现「分片不以明文离开安全边界」。
 */
public final class SoftwareHsm {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec masterKey;
    private final SecureRandom random = new SecureRandom();

    public SoftwareHsm(byte[] masterKey) {
        if (masterKey == null || masterKey.length != 32) {
            throw new CustodyException("HSM_CONFIG_INVALID", "主密钥必须为 32 字节（AES-256）");
        }
        this.masterKey = new SecretKeySpec(masterKey, "AES");
    }

    /** 由口令派生主密钥（PBKDF2-HMAC-SHA256，仅用于演示环境） */
    public static SoftwareHsm fromPassphrase(String passphrase, byte[] salt, int iterations) {
        try {
            javax.crypto.SecretKeyFactory factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            javax.crypto.spec.PBEKeySpec spec = new javax.crypto.spec.PBEKeySpec(
                    passphrase.toCharArray(), salt, iterations, 256);
            return new SoftwareHsm(factory.generateSecret(spec).getEncoded());
        } catch (Exception e) {
            throw new CustodyException("HSM_CONFIG_INVALID", "主密钥派生失败", e);
        }
    }

    /** 加密：输出 IV || 密文 || GCM tag */
    public byte[] seal(byte[] plaintext, String associatedData) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, masterKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(plaintext);
            byte[] out = new byte[IV_LENGTH + ciphertext.length];
            System.arraycopy(iv, 0, out, 0, IV_LENGTH);
            System.arraycopy(ciphertext, 0, out, IV_LENGTH, ciphertext.length);
            return out;
        } catch (Exception e) {
            throw new CustodyException("HSM_ENCRYPT_FAILED", "分片密封失败", e);
        }
    }

    public byte[] open(byte[] sealed, String associatedData) {
        if (sealed == null || sealed.length <= IV_LENGTH) {
            throw new CustodyException("HSM_DECRYPT_FAILED", "密文长度非法");
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(sealed, 0, iv, 0, IV_LENGTH);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, masterKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(sealed, IV_LENGTH, sealed.length - IV_LENGTH);
        } catch (Exception e) {
            throw new CustodyException("HSM_DECRYPT_FAILED", "分片解密失败（密钥或 AAD 不匹配）", e);
        }
    }

    /** 密封分片：绑定 key_set 与参与方，防止分片被跨密钥集挪用 */
    public String sealShare(KeyShare share) {
        String aad = aad(share);
        String payload = share.participantId() + "|" + share.threshold() + "|" + share.participants()
                + "|" + share.curve() + "|" + share.secretShare().toString(16)
                + "|" + Hashing.hex(share.publicKey());
        byte[] sealed = seal(payload.getBytes(StandardCharsets.UTF_8), aad);
        return java.util.Base64.getEncoder().encodeToString(sealed);
    }

    public KeyShare openShare(String sealedBase64, String keySetId, int participantId) {
        byte[] sealed = java.util.Base64.getDecoder().decode(sealedBase64);
        String aad = keySetId + ":" + participantId;
        String payload = new String(open(sealed, aad), StandardCharsets.UTF_8);
        String[] parts = payload.split("\\|");
        if (parts.length != 6) {
            throw new CustodyException("HSM_DECRYPT_FAILED", "分片内容格式非法");
        }
        if (Integer.parseInt(parts[0]) != participantId) {
            throw new CustodyException("HSM_DECRYPT_FAILED", "分片参与方不匹配");
        }
        return new KeyShare(keySetId, participantId,
                Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), parts[3],
                new java.math.BigInteger(parts[4], 16), Hashing.unhex(parts[5]), java.util.List.of());
    }

    private static String aad(KeyShare share) {
        return share.keySetId() + ":" + share.participantId();
    }
}