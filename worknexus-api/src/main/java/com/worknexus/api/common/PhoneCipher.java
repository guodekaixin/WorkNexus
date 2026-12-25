package com.worknexus.api.common;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 手机号 AES/GCM 加解密与展示脱敏。
 *
 * <p>phone_cipher 列保存原始二进制（12 字节 IV + 密文 + 16 字节 GCM tag），
 * phone 列仅保存脱敏展示值，避免明文手机号落库。
 */
@Component
public class PhoneCipher {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    public PhoneCipher(@Value("${worknexus.phone.cipher-key:dev-default-not-a-real-key}") String cipherKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] keyBytes = digest.digest((cipherKey == null ? "" : cipherKey)
                    .getBytes(StandardCharsets.UTF_8));
            this.key = new SecretKeySpec(keyBytes, "AES");
        } catch (Exception ex) {
            throw new IllegalStateException("无法初始化手机号加密器", ex);
        }
    }

    public byte[] encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(iv.length + ciphertext.length)
                    .put(iv).put(ciphertext).array();
        } catch (Exception ex) {
            throw new IllegalStateException("手机号加密失败", ex);
        }
    }

    public String decrypt(byte[] stored) {
        if (stored == null || stored.length <= IV_LENGTH + TAG_BITS / 8) {
            return null;
        }
        try {
            byte[] iv = java.util.Arrays.copyOfRange(stored, 0, IV_LENGTH);
            byte[] ciphertext = java.util.Arrays.copyOfRange(stored, IV_LENGTH, stored.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return null;
        }
    }

    public static String mask(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        int prefix = Math.min(3, phone.length() - 4);
        int suffix = 4;
        return phone.substring(0, prefix)
                + "****"
                + phone.substring(phone.length() - suffix);
    }

    public static String encodeBase64(byte[] stored) {
        return stored == null ? null : Base64.getEncoder().encodeToString(stored);
    }
}
