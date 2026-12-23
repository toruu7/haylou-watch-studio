package com.yingsheng.hayloufun.hr;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Keeps login tokens and API keys encrypted inside SharedPreferences (AES-256-GCM).
 * The key lives in Android Keystore, so it never leaves this phone and is not part of backups.
 *
 * Values saved by older versions are encrypted the first time they are read. A value that can no longer be
 * decrypted reads as empty, which makes the app ask the user to sign in again. If a phone's Keystore is broken,
 * values are kept as before (private to the app, unencrypted) rather than locking the user out.
 */
final class SecretStore {

    static final String PREFIX = "enc1:";
    private static final String TAG = "SecretStore";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "velopulse_secrets_v1";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    /** Decrypted values by "name|stored text", so screens can ask often without calling Keystore each time. */
    private static final Map<String, String> OPENED = new ConcurrentHashMap<>();
    private static SecretKey cachedKey;

    private SecretStore() {}

    static String read(SharedPreferences prefs, String name) {
        String stored = prefs.getString(name, "");
        if (stored == null || stored.isEmpty()) return "";
        if (!stored.startsWith(PREFIX)) {
            String sealed = protect(name, stored);
            // Skip the upgrade if another thread has just saved a newer value.
            if (sealed.startsWith(PREFIX) && stored.equals(prefs.getString(name, ""))) {
                prefs.edit().putString(name, sealed).apply();
            }
            return stored;
        }
        String cacheKey = name + "|" + stored;
        String plain = OPENED.get(cacheKey);
        if (plain != null) return plain;
        try {
            plain = open(key(), name, stored);
            OPENED.put(cacheKey, plain);
            return plain;
        } catch (Exception e) {
            Log.w(TAG, "Saved login can't be read, sign-in needed: " + e.getClass().getSimpleName());
            return "";
        }
    }

    static SharedPreferences.Editor put(SharedPreferences.Editor editor, String name, String value) {
        String v = value == null ? "" : value;
        return editor.putString(name, v.isEmpty() ? "" : protect(name, v));
    }

    private static String protect(String name, String plain) {
        try {
            return seal(key(), name, plain);
        } catch (Exception e) {
            Log.w(TAG, "Android Keystore unavailable: " + e.getClass().getSimpleName());
            return plain;
        }
    }

    private static synchronized SecretKey key() throws Exception {
        if (cachedKey != null) return cachedKey;
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey(KEY_ALIAS, null);
        if (k == null) {
            KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
            gen.init(new KeyGenParameterSpec.Builder(
                    KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            k = gen.generateKey();
        }
        cachedKey = k;
        return k;
    }

    // Plain Java below, so it can be unit tested without a phone.

    static String seal(SecretKey key, String name, String plain) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        byte[] body = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] iv = c.getIV();
        if (iv.length != IV_BYTES) throw new GeneralSecurityException("Unexpected IV length");
        byte[] out = Arrays.copyOf(iv, iv.length + body.length);
        System.arraycopy(body, 0, out, iv.length, body.length);
        return PREFIX + Base64.getEncoder().encodeToString(out);
    }

    static String open(SecretKey key, String name, String stored) throws GeneralSecurityException {
        byte[] all;
        try {
            all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
        } catch (IllegalArgumentException e) {
            throw new GeneralSecurityException("Damaged value", e);
        }
        if (all.length < IV_BYTES + TAG_BITS / 8) throw new GeneralSecurityException("Damaged value");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES));
        c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        return new String(c.doFinal(all, IV_BYTES, all.length - IV_BYTES), StandardCharsets.UTF_8);
    }
}
