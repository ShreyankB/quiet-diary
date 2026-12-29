package com.custom.quietdiary;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Hardware-backed AES-256-GCM encryption for the local diary vault & private photos,
 * plus portable PBKDF2-SHA256 + AES-256-GCM passphrase encryption for .qbackup exports.
 */
public class VaultCrypto {
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "quiet_diary_master_v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;

    private static final byte[] BACKUP_MAGIC = new byte[] { 'Q', 'B', 'K', '1' };
    private static final int SALT_LEN = 16;
    private static final int PBKDF2_ITER = 120_000;

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        KeyStore.Entry existing = ks.getEntry(KEY_ALIAS, null);
        if (existing instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) existing).getSecretKey();
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build();
        kg.init(spec);
        return kg.generateKey();
    }

    /** Format: [1 byte ivLen][iv][ciphertext+tag] */
    public static byte[] encryptLocal(byte[] plaintext) throws Exception {
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
        byte[] iv = cipher.getIV();
        byte[] ct = cipher.doFinal(plaintext);
        ByteBuffer buf = ByteBuffer.allocate(1 + iv.length + ct.length);
        buf.put((byte) iv.length);
        buf.put(iv);
        buf.put(ct);
        return buf.array();
    }

    public static byte[] decryptLocal(byte[] blob) throws Exception {
        ByteBuffer buf = ByteBuffer.wrap(blob);
        int ivLen = buf.get() & 0xFF;
        byte[] iv = new byte[ivLen];
        buf.get(iv);
        byte[] ct = new byte[buf.remaining()];
        buf.get(ct);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(ct);
    }

    /** Portable backup format: ['Q','B','K','1'][16B salt][12B iv][AES-256-GCM ciphertext+tag] */
    public static byte[] encryptBackup(byte[] plaintext, char[] passphrase) throws Exception {
        SecureRandom sr = new SecureRandom();
        byte[] salt = new byte[SALT_LEN];
        byte[] iv = new byte[GCM_IV_LEN];
        sr.nextBytes(salt);
        sr.nextBytes(iv);

        SecretKey key = deriveKey(passphrase, salt);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] ct = cipher.doFinal(plaintext);

        ByteArrayOutputStream out = new ByteArrayOutputStream(BACKUP_MAGIC.length + SALT_LEN + GCM_IV_LEN + ct.length);
        out.write(BACKUP_MAGIC);
        out.write(salt);
        out.write(iv);
        out.write(ct);
        return out.toByteArray();
    }

    public static byte[] decryptBackup(byte[] blob, char[] passphrase) throws Exception {
        if (blob.length < BACKUP_MAGIC.length + SALT_LEN + GCM_IV_LEN + 16) {
            throw new IllegalArgumentException("Invalid backup file");
        }
        for (int i = 0; i < BACKUP_MAGIC.length; i++) {
            if (blob[i] != BACKUP_MAGIC[i]) throw new IllegalArgumentException("Unrecognized backup format");
        }
        ByteBuffer buf = ByteBuffer.wrap(blob, BACKUP_MAGIC.length, blob.length - BACKUP_MAGIC.length);
        byte[] salt = new byte[SALT_LEN];
        byte[] iv = new byte[GCM_IV_LEN];
        buf.get(salt);
        buf.get(iv);
        byte[] ct = new byte[buf.remaining()];
        buf.get(ct);

        SecretKey key = deriveKey(passphrase, salt);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(ct);
    }

    private static SecretKey deriveKey(char[] passphrase, byte[] salt) throws Exception {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        KeySpec spec = new PBEKeySpec(passphrase, salt, PBKDF2_ITER, 256);
        byte[] raw = f.generateSecret(spec).getEncoded();
        return new SecretKeySpec(raw, "AES");
    }
}
