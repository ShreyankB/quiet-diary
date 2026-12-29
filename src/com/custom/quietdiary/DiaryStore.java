package com.custom.quietdiary;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Encrypted local diary storage:
 * - filesDir/vault/entries.enc (AES-256-GCM via Android Keystore)
 * - filesDir/vault/img_<id>.enc (AES-256-GCM encrypted private photos; never in Gallery)
 * - Portable .qbackup export/import (PBKDF2-SHA256 + AES-256-GCM)
 */
public class DiaryStore {

    private static File vaultDir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "vault");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File entriesFile(Context ctx) {
        return new File(vaultDir(ctx), "entries.enc");
    }

    private static File photoFile(Context ctx, String photoId) {
        return new File(vaultDir(ctx), "img_" + photoId + ".enc");
    }

    public static List<Entry> load(Context ctx) throws Exception {
        File f = entriesFile(ctx);
        if (!f.exists() || f.length() == 0) return new ArrayList<>();
        byte[] blob = readAll(f);
        byte[] plain = VaultCrypto.decryptLocal(blob);
        JSONArray arr = new JSONArray(new String(plain, StandardCharsets.UTF_8));
        List<Entry> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) out.add(Entry.fromJson(o));
        }
        sortDescending(out);
        return out;
    }

    public static void save(Context ctx, List<Entry> entries) throws Exception {
        sortDescending(entries);
        JSONArray arr = new JSONArray();
        for (Entry e : entries) arr.put(e.toJson());
        byte[] plain = arr.toString().getBytes(StandardCharsets.UTF_8);
        byte[] enc = VaultCrypto.encryptLocal(plain);
        File target = entriesFile(ctx);
        File tmp = new File(vaultDir(ctx), "entries.enc.tmp");
        writeAll(tmp, enc);
        if (!tmp.renameTo(target)) {
            writeAll(target, enc);
            tmp.delete();
        }
    }

    public static void sortDescending(List<Entry> list) {
        Collections.sort(list, (a, b) -> Long.compare(b.timestampMs, a.timestampMs));
    }

    /** Copies picked image, downscales safely to max 1440px, encrypts with AES-256-GCM inside vault. */
    public static String saveEncryptedPhoto(Context ctx, Uri uri) throws Exception {
        byte[] raw;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("Cannot open photo");
            raw = readStream(in);
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
        int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = 1;
        while (maxDim / sample > 1440) sample *= 2;

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
        if (bmp == null) throw new IllegalStateException("Unsupported image format");

        // Final exact scale clamp
        int curMax = Math.max(bmp.getWidth(), bmp.getHeight());
        if (curMax > 1440) {
            float sc = 1440f / curMax;
            Matrix m = new Matrix();
            m.postScale(sc, sc);
            Bitmap scaled = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (scaled != bmp) bmp.recycle();
            bmp = scaled;
        }

        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 82, jpeg);
        bmp.recycle();

        String photoId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        byte[] enc = VaultCrypto.encryptLocal(jpeg.toByteArray());
        writeAll(photoFile(ctx, photoId), enc);
        return photoId;
    }

    public static Bitmap loadEncryptedPhoto(Context ctx, String photoId, int maxPx) {
        String cacheKey = photoId + "_" + maxPx;
        Bitmap cached = QuietSession.getCachedPhoto(cacheKey);
        if (cached != null) return cached;
        try {
            File f = photoFile(ctx, photoId);
            if (!f.exists()) return null;
            byte[] plain = VaultCrypto.decryptLocal(readAll(f));
            BitmapFactory.Options opts = new BitmapFactory.Options();
            if (maxPx > 0) {
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(plain, 0, plain.length, opts);
                int maxDim = Math.max(opts.outWidth, opts.outHeight);
                int sample = 1;
                while (maxDim / sample > maxPx * 2) sample *= 2;
                opts.inJustDecodeBounds = false;
                opts.inSampleSize = sample;
            }
            Bitmap bmp = BitmapFactory.decodeByteArray(plain, 0, plain.length, opts);
            if (bmp != null) QuietSession.cachePhoto(cacheKey, bmp);
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    public static void deletePhoto(Context ctx, String photoId) {
        File f = photoFile(ctx, photoId);
        if (f.exists()) f.delete();
        QuietSession.removeCachedPhoto(photoId + "_360");
        QuietSession.removeCachedPhoto(photoId + "_0");
    }

    public static byte[] exportEncryptedBackup(Context ctx, List<Entry> entries, char[] passphrase) throws Exception {
        JSONObject root = new JSONObject();
        root.put("app", "Quiet");
        root.put("version", 1);
        root.put("exportedAt", System.currentTimeMillis());

        JSONArray eArr = new JSONArray();
        JSONObject photos = new JSONObject();
        for (Entry e : entries) {
            eArr.put(e.toJson());
            for (String pid : e.photoIds) {
                File pf = photoFile(ctx, pid);
                if (pf.exists() && !photos.has(pid)) {
                    byte[] plain = VaultCrypto.decryptLocal(readAll(pf));
                    photos.put(pid, Base64.encodeToString(plain, Base64.NO_WRAP));
                }
            }
        }
        root.put("entries", eArr);
        root.put("photos", photos);
        return VaultCrypto.encryptBackup(root.toString().getBytes(StandardCharsets.UTF_8), passphrase);
    }

    /** Restores backup into the vault (merges new entries by id without wiping existing ones). */
    public static int importEncryptedBackup(Context ctx, byte[] blob, char[] passphrase, List<Entry> current) throws Exception {
        byte[] plain = VaultCrypto.decryptBackup(blob, passphrase);
        JSONObject root = new JSONObject(new String(plain, StandardCharsets.UTF_8));
        JSONArray eArr = root.optJSONArray("entries");
        JSONObject photos = root.optJSONObject("photos");
        if (eArr == null) throw new IllegalArgumentException("Backup has no entries");

        Set<String> existingIds = new HashSet<>();
        for (Entry e : current) existingIds.add(e.id);

        int added = 0;
        for (int i = 0; i < eArr.length(); i++) {
            JSONObject o = eArr.optJSONObject(i);
            if (o == null) continue;
            Entry e = Entry.fromJson(o);
            if (existingIds.contains(e.id)) continue;
            current.add(e);
            existingIds.add(e.id);
            added++;
            if (photos != null) {
                for (String pid : e.photoIds) {
                    if (photos.has(pid) && !photoFile(ctx, pid).exists()) {
                        byte[] imgPlain = Base64.decode(photos.getString(pid), Base64.NO_WRAP);
                        writeAll(photoFile(ctx, pid), VaultCrypto.encryptLocal(imgPlain));
                    }
                }
            }
        }
        save(ctx, current);
        return added;
    }

    public static int computeStreakDays(List<Entry> entries) {
        if (entries.isEmpty()) return 0;
        Set<String> days = new HashSet<>();
        Calendar c = Calendar.getInstance();
        for (Entry e : entries) {
            c.setTimeInMillis(e.timestampMs);
            days.add(dayKey(c));
        }
        Calendar cursor = Calendar.getInstance();
        if (!days.contains(dayKey(cursor))) {
            cursor.add(Calendar.DAY_OF_YEAR, -1);
            if (!days.contains(dayKey(cursor))) return 0;
        }
        int streak = 0;
        while (days.contains(dayKey(cursor))) {
            streak++;
            cursor.add(Calendar.DAY_OF_YEAR, -1);
        }
        return streak;
    }

    public static Map<String, Integer> moodCounts(List<Entry> entries) {
        Map<String, Integer> m = new HashMap<>();
        for (Entry e : entries) {
            String k = e.mood == null ? Entry.MOOD_NEUTRAL : e.mood;
            m.put(k, m.getOrDefault(k, 0) + 1);
        }
        return m;
    }

    public static String dayKey(Calendar c) {
        return c.get(Calendar.YEAR) + "-" + c.get(Calendar.DAY_OF_YEAR);
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            return readStream(in);
        }
    }

    private static byte[] readStream(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static void writeAll(File f, byte[] data) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }
}
