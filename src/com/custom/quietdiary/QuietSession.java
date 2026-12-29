package com.custom.quietdiary;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Holds unlocked diary state strictly in RAM and wipes everything cleanly when locked.
 */
public class QuietSession {
    public static final String PREFS = "quiet_prefs";
    public static final String KEY_LOCK_TIMEOUT_SEC = "lock_timeout_sec";

    private static boolean unlocked = false;
    private static long lastBackgroundMs = 0L;
    private static List<Entry> entries = new ArrayList<>();
    private static final Map<String, Bitmap> photoCache = new HashMap<>();

    public static boolean isUnlocked(Context ctx) {
        if (!unlocked) return false;
        if (lastBackgroundMs > 0L) {
            int timeoutSec = getLockTimeoutSec(ctx);
            if (System.currentTimeMillis() - lastBackgroundMs > timeoutSec * 1000L) {
                lock();
                return false;
            }
        }
        return true;
    }

    public static void unlock(List<Entry> loaded) {
        entries = loaded != null ? loaded : new ArrayList<>();
        unlocked = true;
        lastBackgroundMs = 0L;
    }

    public static void markForeground() {
        lastBackgroundMs = 0L;
    }

    public static void markBackground() {
        lastBackgroundMs = System.currentTimeMillis();
    }

    public static void lock() {
        unlocked = false;
        lastBackgroundMs = 0L;
        entries.clear();
        for (Bitmap b : photoCache.values()) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
        photoCache.clear();
    }

    public static List<Entry> getEntries() {
        return entries;
    }

    public static Entry findById(String id) {
        for (Entry e : entries) {
            if (e.id.equals(id)) return e;
        }
        return null;
    }

    public static Bitmap getCachedPhoto(String photoId) {
        Bitmap b = photoCache.get(photoId);
        return (b != null && !b.isRecycled()) ? b : null;
    }

    public static void cachePhoto(String photoId, Bitmap bmp) {
        if (photoCache.size() > 16) {
            photoCache.clear();
        }
        photoCache.put(photoId, bmp);
    }

    public static void removeCachedPhoto(String photoId) {
        photoCache.remove(photoId);
    }

    public static int getLockTimeoutSec(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return p.getInt(KEY_LOCK_TIMEOUT_SEC, 0); // Default: lock immediately on leaving app
    }

    public static void setLockTimeoutSec(Context ctx, int sec) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_LOCK_TIMEOUT_SEC, sec).apply();
    }
}
