package com.custom.quietdiary;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Talks STRICTLY to loopback http://127.0.0.1:8080 (on-device llama-server).
 * Zero cloud calls, zero telemetry, entries never leave your phone.
 */
public class LocalReflectClient {
    public static final String ENDPOINT = "http://127.0.0.1:8080/v1/chat/completions";
    public static final String HEALTH = "http://127.0.0.1:8080/health";

    public static class Reflection {
        public String mood = Entry.MOOD_NEUTRAL;
        public List<String> tags = new ArrayList<>();
        public String summary = "";
        public String question = "";
        public long elapsedMs;
    }

    public interface ReflectCallback {
        void onResult(Reflection r);
        void onError(String message);
    }

    public interface HealthCallback {
        void onStatus(boolean online);
    }

    public interface TextCallback {
        void onResult(String text, long elapsedMs);
        void onError(String message);
    }

    public static void checkHealth(HealthCallback cb) {
        new Thread(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(HEALTH).openConnection();
                c.setConnectTimeout(1200);
                c.setReadTimeout(1200);
                cb.onStatus(c.getResponseCode() == 200);
            } catch (Throwable t) {
                cb.onStatus(false);
            } finally {
                if (c != null) c.disconnect();
            }
        }).start();
    }

    /**
     * Uses compact focused calls (far more reliable on small 0.5B models than one giant JSON blob!)
     * while reusing llama-server's KV cache for fast responses.
     */
    public static void analyzeEntry(String title, String body, ReflectCallback cb) {
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try {
                String text = ((title == null ? "" : title.trim()) + "\n" + (body == null ? "" : body.trim())).trim();
                if (text.length() > 1400) text = text.substring(0, 1400);

                Reflection r = new Reflection();

                // 1. Mood (single word)
                String moodRaw = ask(
                    "Read this private diary entry and reply with ONLY one mood word from: Calm, Good, Grateful, Inspired, Neutral, Tired, Anxious, Heavy.",
                    text, 5, 0.0
                );
                r.mood = Entry.normalizeMood(moodRaw);

                // 2. Gentle 1-sentence reflection summary + 1 follow-up question
                String sumRaw = ask(
                    "You are a warm, quiet journaling companion. Write ONE gentle sentence summarizing the feeling or theme of this diary entry. Speak softly, never judge, no bullet points.",
                    text, 48, 0.35
                );
                r.summary = cleanLine(sumRaw);

                String qRaw = ask(
                    "Ask ONE short, thoughtful, open-ended reflection question based on this diary entry. Output ONLY the question.",
                    text, 36, 0.45
                );
                r.question = cleanLine(qRaw);

                // 3. Lightweight keyword-smart tag suggestions (always reliable!)
                r.tags = suggestTags(text);
                r.elapsedMs = System.currentTimeMillis() - t0;
                cb.onResult(r);
            } catch (Throwable t) {
                cb.onError(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
            }
        }).start();
    }

    public static void weeklyReflection(List<Entry> recent, TextCallback cb) {
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try {
                StringBuilder digest = new StringBuilder();
                int count = Math.min(7, recent.size());
                for (int i = 0; i < count; i++) {
                    Entry e = recent.get(i);
                    String snippet = (e.title + " " + e.body).replace("\n", " ").trim();
                    if (snippet.length() > 160) snippet = snippet.substring(0, 160) + "...";
                    digest.append("- [").append(e.mood).append("] ").append(snippet).append("\n");
                }
                String out = ask(
                    "You are a calm, empathetic personal journal companion. Based on these recent diary notes, write 2-3 short gentle sentences noticing mood patterns, themes, and one kind encouragement for the week ahead.",
                    digest.toString(), 110, 0.35
                );
                cb.onResult(cleanLine(out), System.currentTimeMillis() - t0);
            } catch (Throwable t) {
                cb.onError(t.getMessage() != null ? t.getMessage() : "Local AI server paused");
            }
        }).start();
    }

    private static String ask(String sys, String user, int maxTokens, double temp) throws Exception {
        JSONObject body = new JSONObject();
        body.put("temperature", temp);
        body.put("max_tokens", maxTokens);
        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", sys));
        msgs.put(new JSONObject().put("role", "user").put("content", user));
        body.put("messages", msgs);

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(ENDPOINT).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(2200);
            conn.setReadTimeout(25000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (conn.getResponseCode() != 200) {
                throw new IllegalStateException("HTTP " + conn.getResponseCode());
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();

            JSONObject resp = new JSONObject(sb.toString());
            return resp.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
                .trim();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String cleanLine(String s) {
        if (s == null) return "";
        return s.replace("\"", "").replaceAll("\\s+", " ").trim();
    }

    public static List<String> suggestTags(String text) {
        String l = " " + text.toLowerCase(Locale.ROOT) + " ";
        List<String> out = new ArrayList<>();
        if (hasAny(l, "work", "office", "manager", "team", "meeting", "project", "deadline", "client", "career", "job")) out.add("Work");
        if (hasAny(l, "feel", "felt", "emotion", "heart", "lonely", "happy", "sad", "anxious", "stress", "peace", "overwhelm")) out.add("Feelings");
        if (hasAny(l, "grateful", "thankful", "blessed", "appreciate", "lucky", "gratitude")) out.add("Gratitude");
        if (hasAny(l, "family", "mom", "dad", "friend", "home", "life", "weekend", "relationship", "love")) out.add("Personal");
        if (hasAny(l, "gym", "walk", "run", "sleep", "tired", "workout", "health", "doctor", "energy", "rest")) out.add("Health");
        if (hasAny(l, "study", "learn", "book", "read", "course", "exam", "code", "practice")) out.add("Study");
        if (hasAny(l, "grow", "better", "habit", "goal", "improve", "lesson", "proud", "progress")) out.add("Growth");
        if (hasAny(l, "idea", "thought", "dream", "build", "create", "imagine", "plan")) out.add("Idea");
        if (out.size() > 3) return out.subList(0, 3);
        return out;
    }

    private static boolean hasAny(String hay, String... needles) {
        for (String n : needles) {
            if (hay.contains(n)) return true;
        }
        return false;
    }
}
