package com.custom.quietdiary;

import android.graphics.Color;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class Entry {
    public static final String MOOD_CALM = "Calm";
    public static final String MOOD_GOOD = "Good";
    public static final String MOOD_GRATEFUL = "Grateful";
    public static final String MOOD_INSPIRED = "Inspired";
    public static final String MOOD_TIRED = "Tired";
    public static final String MOOD_ANXIOUS = "Anxious";
    public static final String MOOD_HEAVY = "Heavy";
    public static final String MOOD_NEUTRAL = "Neutral";

    public static final String[] ALL_MOODS = new String[] {
        MOOD_CALM, MOOD_GOOD, MOOD_GRATEFUL, MOOD_INSPIRED,
        MOOD_NEUTRAL, MOOD_TIRED, MOOD_ANXIOUS, MOOD_HEAVY
    };

    public static final String[] DEFAULT_TAGS = new String[] {
        "Personal", "Work", "Feelings", "Gratitude",
        "Health", "Study", "Growth", "Idea"
    };

    public String id;
    public long timestampMs;     // Entry date/time (editable for past days)
    public long updatedAtMs;
    public String title;
    public String body;
    public String mood;
    public List<String> tags = new ArrayList<>();
    public List<String> photoIds = new ArrayList<>();
    public String aiSummary = "";
    public String aiPrompt = "";

    public Entry() {
        this.id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        this.timestampMs = now;
        this.updatedAtMs = now;
        this.title = "";
        this.body = "";
        this.mood = MOOD_CALM;
    }

    public static int moodColor(String mood) {
        if (MOOD_CALM.equals(mood)) return Color.rgb(34, 211, 238);      // Soft Teal
        if (MOOD_GOOD.equals(mood)) return Color.rgb(74, 222, 128);      // Calm Mint
        if (MOOD_GRATEFUL.equals(mood)) return Color.rgb(245, 196, 81);  // Warm Amber
        if (MOOD_INSPIRED.equals(mood)) return Color.rgb(167, 139, 250); // Soft Lavender
        if (MOOD_TIRED.equals(mood)) return Color.rgb(129, 140, 248);    // Dusk Indigo
        if (MOOD_ANXIOUS.equals(mood)) return Color.rgb(251, 146, 60);   // Warm Peach
        if (MOOD_HEAVY.equals(mood)) return Color.rgb(248, 113, 113);    // Muted Rose
        return Color.rgb(148, 163, 184);                                 // Slate
    }

    public static String normalizeMood(String raw) {
        if (raw == null) return MOOD_NEUTRAL;
        String l = raw.toLowerCase();
        if (l.contains("calm") || l.contains("peace") || l.contains("relax")) return MOOD_CALM;
        if (l.contains("good") || l.contains("happy") || l.contains("joy") || l.contains("great")) return MOOD_GOOD;
        if (l.contains("grate") || l.contains("thank") || l.contains("bless")) return MOOD_GRATEFUL;
        if (l.contains("inspir") || l.contains("excit") || l.contains("motiv") || l.contains("proud")) return MOOD_INSPIRED;
        if (l.contains("tire") || l.contains("drain") || l.contains("exhaust") || l.contains("sleep")) return MOOD_TIRED;
        if (l.contains("anxi") || l.contains("stress") || l.contains("worr") || l.contains("nerv")) return MOOD_ANXIOUS;
        if (l.contains("heav") || l.contains("sad") || l.contains("down") || l.contains("low") || l.contains("upset") || l.contains("angry")) return MOOD_HEAVY;
        return MOOD_NEUTRAL;
    }

    public int wordCount() {
        String combined = ((title == null ? "" : title) + " " + (body == null ? "" : body)).trim();
        if (combined.isEmpty()) return 0;
        return combined.split("\\s+").length;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("timestampMs", timestampMs);
        o.put("updatedAtMs", updatedAtMs);
        o.put("title", title == null ? "" : title);
        o.put("body", body == null ? "" : body);
        o.put("mood", mood == null ? MOOD_NEUTRAL : mood);
        JSONArray tArr = new JSONArray();
        for (String t : tags) tArr.put(t);
        o.put("tags", tArr);
        JSONArray pArr = new JSONArray();
        for (String p : photoIds) pArr.put(p);
        o.put("photoIds", pArr);
        o.put("aiSummary", aiSummary == null ? "" : aiSummary);
        o.put("aiPrompt", aiPrompt == null ? "" : aiPrompt);
        return o;
    }

    public static Entry fromJson(JSONObject o) {
        Entry e = new Entry();
        e.id = o.optString("id", e.id);
        e.timestampMs = o.optLong("timestampMs", e.timestampMs);
        e.updatedAtMs = o.optLong("updatedAtMs", e.timestampMs);
        e.title = o.optString("title", "");
        e.body = o.optString("body", "");
        e.mood = o.optString("mood", MOOD_NEUTRAL);
        e.tags = new ArrayList<>();
        JSONArray tArr = o.optJSONArray("tags");
        if (tArr != null) {
            for (int i = 0; i < tArr.length(); i++) {
                String v = tArr.optString(i, "").trim();
                if (!v.isEmpty()) e.tags.add(v);
            }
        }
        e.photoIds = new ArrayList<>();
        JSONArray pArr = o.optJSONArray("photoIds");
        if (pArr != null) {
            for (int i = 0; i < pArr.length(); i++) {
                String v = pArr.optString(i, "").trim();
                if (!v.isEmpty()) e.photoIds.add(v);
            }
        }
        e.aiSummary = o.optString("aiSummary", "");
        e.aiPrompt = o.optString("aiPrompt", "");
        return e;
    }
}
