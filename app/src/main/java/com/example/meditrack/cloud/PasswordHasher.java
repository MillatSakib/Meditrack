package com.example.meditrack.cloud;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Password hashing and verification using PBKDF2-HMAC-SHA256 with per-user random salt
 * and constant-time comparison. Implemented directly over javax.crypto.Mac("HmacSHA256")
 * so it works identically on Android API 21+ and JVM unit tests.
 *
 * Stored format: pbkdf2_sha256$<iterations>$<saltBase64>$<hashBase64>
 */
public final class PasswordHasher {

    private static final String ALGORITHM_PREFIX = "pbkdf2_sha256";
    private static final int DEFAULT_ITERATIONS = 65536;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BYTES = 32;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private PasswordHasher() {
    }

    /**
     * Hashes a plaintext password with a fresh 16-byte cryptographic random salt.
     */
    public static String hashPassword(String plainPassword) {
        if (plainPassword == null) {
            throw new IllegalArgumentException("Password cannot be null");
        }
        byte[] salt = new byte[SALT_BYTES];
        SECURE_RANDOM.nextBytes(salt);
        byte[] hash = pbkdf2HmacSha256(
                plainPassword.getBytes(StandardCharsets.UTF_8),
                salt,
                DEFAULT_ITERATIONS,
                KEY_BYTES
        );
        return ALGORITHM_PREFIX + "$"
                + DEFAULT_ITERATIONS + "$"
                + Base64Codec.encode(salt) + "$"
                + Base64Codec.encode(hash);
    }

    /**
     * Verifies a plaintext password against a stored PBKDF2-HMAC-SHA256 hash in constant time.
     */
    public static boolean verifyPassword(String plainPassword, String storedHash) {
        if (plainPassword == null || storedHash == null || storedHash.isEmpty()) {
            return false;
        }
        String[] parts = storedHash.split("\\$");
        if (parts.length != 4 || !ALGORITHM_PREFIX.equals(parts[0])) {
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[1]);
            if (iterations <= 0) {
                return false;
            }
            byte[] salt = Base64Codec.decode(parts[2]);
            byte[] expectedHash = Base64Codec.decode(parts[3]);
            byte[] actualHash = pbkdf2HmacSha256(
                    plainPassword.getBytes(StandardCharsets.UTF_8),
                    salt,
                    iterations,
                    expectedHash.length
            );
            return MessageDigest.isEqual(expectedHash, actualHash);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Returns true if the given string already matches our PBKDF2-HMAC-SHA256 hash format.
     */
    public static boolean isHashed(String value) {
        if (value == null) return false;
        String[] parts = value.split("\\$");
        return parts.length == 4 && ALGORITHM_PREFIX.equals(parts[0]);
    }

    /**
     * RFC 2898 PBKDF2 with HMAC-SHA256 (works on all Android API levels 21+).
     */
    public static byte[] pbkdf2HmacSha256(byte[] password, byte[] salt, int iterations, int dkLen) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(password, "HmacSHA256"));
            int hLen = mac.getMacLength();
            int blocks = (dkLen + hLen - 1) / hLen;
            byte[] derived = new byte[blocks * hLen];
            byte[] intBlock = new byte[4];

            for (int block = 1; block <= blocks; block++) {
                intBlock[0] = (byte) (block >>> 24);
                intBlock[1] = (byte) (block >>> 16);
                intBlock[2] = (byte) (block >>> 8);
                intBlock[3] = (byte) block;

                mac.update(salt);
                mac.update(intBlock);
                byte[] u = mac.doFinal();
                byte[] t = u.clone();

                for (int i = 1; i < iterations; i++) {
                    u = mac.doFinal(u);
                    for (int j = 0; j < hLen; j++) {
                        t[j] ^= u[j];
                    }
                }
                System.arraycopy(t, 0, derived, (block - 1) * hLen, hLen);
            }

            if (derived.length == dkLen) {
                return derived;
            }
            byte[] result = new byte[dkLen];
            System.arraycopy(derived, 0, result, 0, dkLen);
            return result;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    public static byte[] hmacSha256(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(message);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    public static byte[] sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
