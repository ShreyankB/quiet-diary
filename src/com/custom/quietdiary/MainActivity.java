package com.custom.quietdiary;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Quiet — 100% offline, AES-256-GCM encrypted personal diary with biometric lock,
 * mood/tag timeline, calendar view, encrypted backups, and local LLM reflection insights.
 */
public class MainActivity extends Activity {
    private static final int TAB_JOURNAL = 0;
    private static final int TAB_CALENDAR = 1;
    private static final int TAB_VAULT = 2;

    private static final int REQ_EXPORT = 3001;
    private static final int REQ_IMPORT = 3002;

    private int currentTab = TAB_JOURNAL;
    private String searchQuery = "";
    private String moodFilter = ""; // empty = all
    private Calendar calMonth = Calendar.getInstance();
    private Calendar selectedCalDay = Calendar.getInstance();
    private boolean llmOnline = false;
    private String weeklyInsightText = "";
    private boolean weeklyBusy = false;

    private FrameLayout rootFrame;
    private View lockScreen;
    private View mainScreen;
    private TextView headerSubtitle;
    private EditText searchInput;
    private HorizontalScrollView moodFilterScroll;
    private LinearLayout moodFilterRow;
    private LinearLayout listContainer;
    private LinearLayout bottomNav;
    private LinearLayout bottomDock;
    private ImageView fabBtn;
    private CancellationSignal bioCancel;

    private final SimpleDateFormat monthFmt = new SimpleDateFormat("MMMM yyyy", Locale.getDefault());
    private final SimpleDateFormat dayNumFmt = new SimpleDateFormat("dd", Locale.getDefault());
    private final SimpleDateFormat monShortFmt = new SimpleDateFormat("MMM", Locale.getDefault());
    private final SimpleDateFormat weekdayFmt = new SimpleDateFormat("EEE", Locale.getDefault());
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat fullDayFmt = new SimpleDateFormat("EEE, dd MMM yyyy", Locale.getDefault());

    private byte[] pendingExportBytes = null;
    private boolean openingChildEditor = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Block screenshots, screen recording, and Recents thumbnail leaks!
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(QuietUi.COL_BG);
        getWindow().setNavigationBarColor(QuietUi.COL_BG);
        getWindow().getDecorView().setBackgroundColor(QuietUi.COL_BG);
        QuietUi.ensureFonts(this);

        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(QuietUi.COL_BG);
        rootFrame.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets sys = insets.getInsets(
                android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout()
            );
            android.graphics.Insets ime = insets.getInsets(android.view.WindowInsets.Type.ime());
            int bot = Math.max(sys.bottom, ime.bottom);
            v.setPadding(sys.left, sys.top, sys.right, bot);
            return insets;
        });

        mainScreen = buildMainUi();
        lockScreen = buildLockUi();
        rootFrame.addView(mainScreen, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rootFrame.addView(lockScreen, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(rootFrame);
        syncLockState(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        openingChildEditor = false;
        QuietSession.markForeground();
        if (QuietSession.isUnlocked(this)) {
            showMain();
            checkLlmQuietly();
            render();
        } else {
            showLock(false);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (bioCancel != null) {
            try { bioCancel.cancel(); } catch (Throwable ignored) {}
            bioCancel = null;
        }
        if (!openingChildEditor && QuietSession.isUnlocked(this)) {
            if (QuietSession.getLockTimeoutSec(this) == 0) {
                QuietSession.lock();
            } else {
                QuietSession.markBackground();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            pendingExportBytes = null;
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_EXPORT && pendingExportBytes != null) {
            byte[] toWrite = pendingExportBytes;
            pendingExportBytes = null;
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new IllegalStateException("Cannot write file");
                os.write(toWrite);
                Toast.makeText(this, "Encrypted backup saved", Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                Toast.makeText(this, "Backup failed: " + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_IMPORT) {
            promptImportPassphrase(uri);
        }
    }

    // ==================== LOCK SCREEN ====================

    private View buildLockUi() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setBackgroundColor(QuietUi.COL_BG);
        l.setPadding(QuietUi.dp(this, 32), 0, QuietUi.dp(this, 32), 0);

        FrameLayout emblem = new FrameLayout(this);
        emblem.setBackground(QuietUi.rippleCircle(QuietUi.COL_CARD, QuietUi.dp(this, 1), QuietUi.COL_BORDER_STRONG));
        ImageView ic = new ImageView(this);
        ic.setImageResource(R.drawable.ic_lock);
        ic.setColorFilter(QuietUi.COL_ACCENT);
        int p = QuietUi.dp(this, 22);
        ic.setPadding(p, p, p, p);
        emblem.addView(ic, new FrameLayout.LayoutParams(QuietUi.dp(this, 76), QuietUi.dp(this, 76)));
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 76), QuietUi.dp(this, 76));
        eLp.bottomMargin = QuietUi.dp(this, 24);
        l.addView(emblem, eLp);

        TextView title = QuietUi.text(this, "Quiet", 32, QuietUi.COL_TEXT, QuietUi.bold, -0.025f);
        title.setGravity(Gravity.CENTER);
        l.addView(title);

        TextView sub = QuietUi.text(this, "Encrypted private journal · Offline only", 13.5f, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0.01f);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, QuietUi.dp(this, 6), 0, QuietUi.dp(this, 42));
        l.addView(sub);

        LinearLayout unlockBtn = new LinearLayout(this);
        unlockBtn.setOrientation(LinearLayout.HORIZONTAL);
        unlockBtn.setGravity(Gravity.CENTER);
        unlockBtn.setPadding(QuietUi.dp(this, 26), QuietUi.dp(this, 14), QuietUi.dp(this, 26), QuietUi.dp(this, 14));
        unlockBtn.setBackground(new RippleDrawable(
            ColorStateList.valueOf(Color.argb(30, 0, 0, 0)),
            QuietUi.roundRect(Color.WHITE, QuietUi.dp(this, 28), 0, 0),
            null
        ));
        ImageView fp = new ImageView(this);
        fp.setImageResource(R.drawable.ic_fingerprint);
        fp.setColorFilter(Color.BLACK);
        LinearLayout.LayoutParams fpLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 20), QuietUi.dp(this, 20));
        fpLp.rightMargin = QuietUi.dp(this, 10);
        unlockBtn.addView(fp, fpLp);
        unlockBtn.addView(QuietUi.text(this, "Unlock diary", 15, Color.BLACK, QuietUi.semi, 0.005f));
        unlockBtn.setOnClickListener(v -> triggerBiometric());
        l.addView(unlockBtn);

        return l;
    }

    private void syncLockState(boolean autoPrompt) {
        if (QuietSession.isUnlocked(this)) {
            showMain();
            checkLlmQuietly();
            render();
        } else {
            showLock(autoPrompt);
        }
    }

    private void showLock(boolean autoPrompt) {
        mainScreen.setVisibility(View.GONE);
        lockScreen.setVisibility(View.VISIBLE);
        if (autoPrompt) triggerBiometric();
    }

    private void showMain() {
        lockScreen.setVisibility(View.GONE);
        mainScreen.setVisibility(View.VISIBLE);
    }

    private void triggerBiometric() {
        try {
            BiometricManager bm = getSystemService(BiometricManager.class);
            int allowed = BiometricManager.Authenticators.BIOMETRIC_STRONG
                | BiometricManager.Authenticators.BIOMETRIC_WEAK
                | BiometricManager.Authenticators.DEVICE_CREDENTIAL;
            if (bm != null && bm.canAuthenticate(allowed) != BiometricManager.BIOMETRIC_SUCCESS) {
                // Device has no lock screen configured — still unlock local AES vault cleanly
                unlockAndLoad();
                return;
            }
            if (bioCancel != null) bioCancel.cancel();
            bioCancel = new CancellationSignal();
            BiometricPrompt prompt = new BiometricPrompt.Builder(this)
                .setTitle("Unlock Quiet")
                .setSubtitle("Your entries are encrypted on this device")
                .setAllowedAuthenticators(allowed)
                .build();
            prompt.authenticate(bioCancel, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    unlockAndLoad();
                }
                @Override
                public void onAuthenticationError(int errorCode, CharSequence errString) {
                    if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                        && errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                        Toast.makeText(MainActivity.this, errString, Toast.LENGTH_SHORT).show();
                    }
                }
            });
        } catch (Throwable t) {
            Toast.makeText(this, "Unlock unavailable: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void unlockAndLoad() {
        try {
            List<Entry> loaded = DiaryStore.load(this);
            QuietSession.unlock(loaded);
            showMain();
            checkLlmQuietly();
            render();
        } catch (Throwable t) {
            Toast.makeText(this, "Could not decrypt vault: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    // ==================== MAIN UI ====================

    private View buildMainUi() {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(QuietUi.COL_BG);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(QuietUi.dp(this, 18), QuietUi.dp(this, 12), QuietUi.dp(this, 18), 0);

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, QuietUi.dp(this, 12));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleCol.addView(QuietUi.text(this, "Quiet", 28, QuietUi.COL_TEXT, QuietUi.bold, -0.025f));
        headerSubtitle = QuietUi.text(this, "", 12.5f, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0.01f);
        titleCol.addView(headerSubtitle);
        header.addView(titleCol);

        ImageView searchBtn = QuietUi.iconBtn(this, R.drawable.ic_search, QuietUi.COL_TEXT_SEC, "Search");
        searchBtn.setOnClickListener(v -> {
            if (currentTab != TAB_JOURNAL) {
                currentTab = TAB_JOURNAL;
                render();
            }
            if (searchInput.getVisibility() == View.VISIBLE) {
                searchInput.setText("");
                searchInput.setVisibility(View.GONE);
                moodFilterScroll.setVisibility(View.GONE);
            } else {
                searchInput.setVisibility(View.VISIBLE);
                moodFilterScroll.setVisibility(View.VISIBLE);
                searchInput.requestFocus();
            }
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 40), QuietUi.dp(this, 40));
        sLp.rightMargin = QuietUi.dp(this, 8);
        header.addView(searchBtn, sLp);

        ImageView lockNowBtn = QuietUi.iconBtn(this, R.drawable.ic_lock, QuietUi.COL_ACCENT, "Lock now");
        lockNowBtn.setOnClickListener(v -> {
            QuietSession.lock();
            showLock(false);
        });
        header.addView(lockNowBtn, new LinearLayout.LayoutParams(QuietUi.dp(this, 40), QuietUi.dp(this, 40)));
        col.addView(header);

        // Search input (collapsible)
        searchInput = new EditText(this);
        searchInput.setHint("Search entries, tags, feelings...");
        searchInput.setHintTextColor(QuietUi.COL_TEXT_DIM);
        searchInput.setTextColor(QuietUi.COL_TEXT);
        searchInput.setTypeface(QuietUi.reg);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        searchInput.setSingleLine(true);
        searchInput.setPadding(QuietUi.dp(this, 16), QuietUi.dp(this, 11), QuietUi.dp(this, 16), QuietUi.dp(this, 11));
        searchInput.setBackground(QuietUi.roundRect(QuietUi.COL_CARD, QuietUi.dp(this, 14), QuietUi.dp(this, 1), QuietUi.COL_BORDER));
        LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        siLp.bottomMargin = QuietUi.dp(this, 8);
        searchInput.setLayoutParams(siLp);
        searchInput.setVisibility(View.GONE);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                searchQuery = s.toString().trim().toLowerCase(Locale.ROOT);
                render();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        col.addView(searchInput);

        // Mood filter row (shown with search)
        moodFilterScroll = new HorizontalScrollView(this);
        moodFilterScroll.setHorizontalScrollBarEnabled(false);
        moodFilterRow = new LinearLayout(this);
        moodFilterRow.setOrientation(LinearLayout.HORIZONTAL);
        moodFilterScroll.addView(moodFilterRow);
        LinearLayout.LayoutParams mfLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mfLp.bottomMargin = QuietUi.dp(this, 10);
        moodFilterScroll.setVisibility(View.GONE);
        col.addView(moodFilterScroll, mfLp);

        // Scrollable content area
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(0, QuietUi.dp(this, 2), 0, QuietUi.dp(this, 20));
        scroll.addView(listContainer);
        col.addView(scroll);

        // Unified floating bottom dock: [Journal | Calendar | Vault] capsule + circular [+] button
        bottomDock = new LinearLayout(this);
        bottomDock.setOrientation(LinearLayout.HORIZONTAL);
        bottomDock.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dkLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dkLp.topMargin = QuietUi.dp(this, 8);
        dkLp.bottomMargin = QuietUi.dp(this, 10);

        bottomNav = new LinearLayout(this);
        bottomNav.setOrientation(LinearLayout.HORIZONTAL);
        bottomNav.setGravity(Gravity.CENTER_VERTICAL);
        bottomNav.setPadding(QuietUi.dp(this, 5), QuietUi.dp(this, 5), QuietUi.dp(this, 5), QuietUi.dp(this, 5));
        bottomNav.setBackground(QuietUi.roundRect(Color.rgb(13, 13, 18), QuietUi.dp(this, 29), QuietUi.dp(this, 1), QuietUi.COL_BORDER_STRONG));
        bottomNav.setLayoutParams(new LinearLayout.LayoutParams(0, QuietUi.dp(this, 58), 1f));
        bottomDock.addView(bottomNav);

        fabBtn = new ImageView(this);
        fabBtn.setImageResource(R.drawable.ic_plus);
        fabBtn.setColorFilter(Color.BLACK);
        fabBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int fp = QuietUi.dp(this, 17);
        fabBtn.setPadding(fp, fp, fp, fp);
        fabBtn.setBackground(new RippleDrawable(
            ColorStateList.valueOf(Color.argb(35, 0, 0, 0)),
            QuietUi.roundRect(QuietUi.COL_ACCENT, QuietUi.dp(this, 29), 0, 0),
            null
        ));
        fabBtn.setContentDescription("Write new entry");
        fabBtn.setOnClickListener(v -> openEditor(null, currentTab == TAB_CALENDAR ? selectedCalDay.getTimeInMillis() : 0L));
        LinearLayout.LayoutParams fabLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 58), QuietUi.dp(this, 58));
        fabLp.leftMargin = QuietUi.dp(this, 10);
        bottomDock.addView(fabBtn, fabLp);

        col.addView(bottomDock, dkLp);

        wrap.addView(col, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        return wrap;
    }

    private void openEditor(String entryId, long presetDateMs) {
        openingChildEditor = true;
        Intent i = new Intent(this, EditorActivity.class);
        if (entryId != null) i.putExtra("entry_id", entryId);
        if (presetDateMs > 0L) i.putExtra("preset_date_ms", presetDateMs);
        startActivity(i);
    }

    private void render() {
        List<Entry> entries = QuietSession.getEntries();
        int streak = DiaryStore.computeStreakDays(entries);
        String sub = entries.size() + (entries.size() == 1 ? " entry" : " entries")
            + (streak > 0 ? "  ·  " + streak + " day streak" : "  ·  Private vault");
        headerSubtitle.setText(sub);

        // Rebuild mood filter row
        moodFilterRow.removeAllViews();
        TextView allPill = QuietUi.pill(this, "All", QuietUi.COL_TEXT, moodFilter.isEmpty());
        allPill.setOnClickListener(v -> { moodFilter = ""; render(); });
        moodFilterRow.addView(allPill);
        for (String m : Entry.ALL_MOODS) {
            boolean act = m.equals(moodFilter);
            TextView p = QuietUi.pill(this, m, Entry.moodColor(m), act);
            p.setOnClickListener(v -> { moodFilter = act ? "" : m; render(); });
            moodFilterRow.addView(p);
        }

        // Bottom Nav (keep + button visible across all tabs so dock width never shifts!)
        renderBottomNav();
        fabBtn.setVisibility(View.VISIBLE);

        // Content
        listContainer.removeAllViews();
        if (currentTab == TAB_JOURNAL) renderJournalTab(entries);
        else if (currentTab == TAB_CALENDAR) renderCalendarTab(entries);
        else renderVaultTab(entries);
    }

    private void renderBottomNav() {
        bottomNav.removeAllViews();
        int[] icons = { R.drawable.ic_book, R.drawable.ic_calendar, R.drawable.ic_shield };
        String[] labels = { "Journal", "Calendar", "Vault" };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            boolean sel = currentTab == i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            if (sel) {
                item.setBackground(QuietUi.roundRect(Color.argb(34, 167, 139, 250), QuietUi.dp(this, 24), 0, 0));
            } else {
                item.setBackground(QuietUi.rippleRect(Color.TRANSPARENT, QuietUi.dp(this, 24), 0, 0));
            }
            ImageView iv = new ImageView(this);
            iv.setImageResource(icons[i]);
            iv.setColorFilter(sel ? QuietUi.COL_ACCENT : QuietUi.COL_TEXT_DIM);
            item.addView(iv, new LinearLayout.LayoutParams(QuietUi.dp(this, 19), QuietUi.dp(this, 19)));
            TextView lbl = QuietUi.text(this, labels[i], 10.5f, sel ? QuietUi.COL_TEXT : QuietUi.COL_TEXT_DIM, sel ? QuietUi.semi : QuietUi.med, 0.01f);
            lbl.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lLp.topMargin = QuietUi.dp(this, 2);
            item.addView(lbl, lLp);
            item.setOnClickListener(v -> {
                currentTab = idx;
                if (idx != TAB_JOURNAL) {
                    searchInput.setVisibility(View.GONE);
                    moodFilterScroll.setVisibility(View.GONE);
                }
                render();
            });
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i < 2) iLp.rightMargin = QuietUi.dp(this, 2);
            bottomNav.addView(item, iLp);
        }
    }

    // ==================== TAB 1: JOURNAL TIMELINE ====================

    private void renderJournalTab(List<Entry> entries) {
        List<Entry> filtered = new ArrayList<>();
        for (Entry e : entries) {
            if (!moodFilter.isEmpty() && !moodFilter.equals(e.mood)) continue;
            if (!searchQuery.isEmpty()) {
                boolean match = e.title.toLowerCase(Locale.ROOT).contains(searchQuery)
                    || e.body.toLowerCase(Locale.ROOT).contains(searchQuery)
                    || e.mood.toLowerCase(Locale.ROOT).contains(searchQuery);
                if (!match) {
                    for (String t : e.tags) {
                        if (t.toLowerCase(Locale.ROOT).contains(searchQuery)) { match = true; break; }
                    }
                }
                if (!match) continue;
            }
            filtered.add(e);
        }

        if (filtered.isEmpty()) {
            renderEmptyJournal(!searchQuery.isEmpty() || !moodFilter.isEmpty());
            return;
        }

        String lastMonth = "";
        for (Entry e : filtered) {
            String m = monthFmt.format(new Date(e.timestampMs));
            if (!m.equals(lastMonth)) {
                lastMonth = m;
                TextView mh = QuietUi.text(this, m.toUpperCase(Locale.ROOT), 11, QuietUi.COL_TEXT_DIM, QuietUi.semi, 0.10f);
                mh.setPadding(QuietUi.dp(this, 4), QuietUi.dp(this, 14), 0, QuietUi.dp(this, 8));
                listContainer.addView(mh);
            }
            listContainer.addView(makeEntryCard(e));
        }
    }

    private View makeEntryCard(Entry e) {
        int mCol = Entry.moodColor(e.mood);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(QuietUi.dp(this, 14), QuietUi.dp(this, 14), QuietUi.dp(this, 14), QuietUi.dp(this, 14));
        card.setBackground(QuietUi.rippleRect(QuietUi.COL_CARD, QuietUi.dp(this, 18), QuietUi.dp(this, 1), QuietUi.COL_BORDER));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = QuietUi.dp(this, 10);
        card.setLayoutParams(cLp);

        // Top row: date badge + mood chip + time (cleanly aligned!)
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        Date d = new Date(e.timestampMs);
        TextView dateChip = QuietUi.text(this,
            dayNumFmt.format(d) + " " + monShortFmt.format(d).toUpperCase(Locale.ROOT)
                + " · " + weekdayFmt.format(d) + " · " + timeFmt.format(d),
            11.5f, QuietUi.COL_TEXT_SEC, QuietUi.semi, 0.025f);
        dateChip.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(dateChip);

        View dot = new View(this);
        dot.setBackground(QuietUi.roundRect(mCol, QuietUi.dp(this, 4), 0, 0));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 7), QuietUi.dp(this, 7));
        dLp.rightMargin = QuietUi.dp(this, 5);
        top.addView(dot, dLp);
        top.addView(QuietUi.text(this, e.mood, 11.5f, mCol, QuietUi.med, 0.01f));
        card.addView(top);

        // Title
        if (!e.title.trim().isEmpty()) {
            TextView tv = QuietUi.text(this, e.title.trim(), 16, QuietUi.COL_TEXT, QuietUi.semi, -0.01f);
            tv.setPadding(0, QuietUi.dp(this, 8), 0, 0);
            tv.setMaxLines(1);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(tv);
        }

        // Body snippet
        if (!e.body.trim().isEmpty()) {
            TextView bv = QuietUi.text(this, e.body.trim(), 14, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0f);
            bv.setLineSpacing(QuietUi.dp(this, 2), 1.15f);
            bv.setMaxLines(3);
            bv.setEllipsize(TextUtils.TruncateAt.END);
            bv.setPadding(0, QuietUi.dp(this, e.title.trim().isEmpty() ? 8 : 4), 0, 0);
            card.addView(bv);
        }

        // Thumbnail preview if encrypted photos exist
        if (!e.photoIds.isEmpty()) {
            LinearLayout thumbs = new LinearLayout(this);
            thumbs.setOrientation(LinearLayout.HORIZONTAL);
            thumbs.setPadding(0, QuietUi.dp(this, 10), 0, 0);
            int maxShow = Math.min(3, e.photoIds.size());
            for (int i = 0; i < maxShow; i++) {
                ImageView iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackground(QuietUi.roundRect(QuietUi.COL_ELEV, QuietUi.dp(this, 10), 0, 0));
                iv.setClipToOutline(true);
                Bitmap bmp = DiaryStore.loadEncryptedPhoto(this, e.photoIds.get(i), 240);
                if (bmp != null) iv.setImageBitmap(bmp);
                LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 56), QuietUi.dp(this, 56));
                iLp.rightMargin = QuietUi.dp(this, 7);
                thumbs.addView(iv, iLp);
            }
            if (e.photoIds.size() > 3) {
                TextView more = QuietUi.text(this, "+" + (e.photoIds.size() - 3), 12, QuietUi.COL_TEXT_SEC, QuietUi.semi, 0f);
                more.setGravity(Gravity.CENTER);
                more.setBackground(QuietUi.roundRect(QuietUi.COL_ELEV, QuietUi.dp(this, 10), 0, 0));
                thumbs.addView(more, new LinearLayout.LayoutParams(QuietUi.dp(this, 56), QuietUi.dp(this, 56)));
            }
            card.addView(thumbs);
        }

        // Tags row (only added when entry has tags — zero wasted gap!)
        if (!e.tags.isEmpty()) {
            LinearLayout foot = new LinearLayout(this);
            foot.setOrientation(LinearLayout.HORIZONTAL);
            foot.setGravity(Gravity.CENTER_VERTICAL);
            foot.setPadding(0, QuietUi.dp(this, 10), 0, 0);

            int shown = Math.min(4, e.tags.size());
            for (int i = 0; i < shown; i++) {
                TextView tg = QuietUi.text(this, e.tags.get(i), 10.5f, QuietUi.COL_TEXT_SEC, QuietUi.med, 0.01f);
                tg.setPadding(QuietUi.dp(this, 8), QuietUi.dp(this, 3), QuietUi.dp(this, 8), QuietUi.dp(this, 3));
                tg.setBackground(QuietUi.roundRect(QuietUi.COL_ELEV, QuietUi.dp(this, 9), 0, 0));
                LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tLp.rightMargin = QuietUi.dp(this, 6);
                foot.addView(tg, tLp);
            }
            card.addView(foot);
        }

        card.setOnClickListener(v -> openEditor(e.id, 0L));
        return card;
    }

    private void renderEmptyJournal(boolean isFiltering) {
        LinearLayout empty = new LinearLayout(this);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setGravity(Gravity.CENTER_HORIZONTAL);
        empty.setPadding(QuietUi.dp(this, 16), QuietUi.dp(this, 76), QuietUi.dp(this, 16), 0);

        FrameLayout emblem = new FrameLayout(this);
        emblem.setBackground(QuietUi.roundRect(QuietUi.COL_CARD, QuietUi.dp(this, 30), QuietUi.dp(this, 1), QuietUi.COL_BORDER));
        ImageView ic = new ImageView(this);
        ic.setImageResource(isFiltering ? R.drawable.ic_search : R.drawable.ic_book);
        ic.setColorFilter(QuietUi.COL_ACCENT);
        int p = QuietUi.dp(this, 16);
        ic.setPadding(p, p, p, p);
        emblem.addView(ic, new FrameLayout.LayoutParams(QuietUi.dp(this, 60), QuietUi.dp(this, 60)));
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 60), QuietUi.dp(this, 60));
        eLp.bottomMargin = QuietUi.dp(this, 18);
        empty.addView(emblem, eLp);

        TextView h = QuietUi.text(this, isFiltering ? "No matching entries" : "Your quiet space", 21, QuietUi.COL_TEXT, QuietUi.semi, -0.015f);
        h.setGravity(Gravity.CENTER);
        empty.addView(h);

        TextView s = QuietUi.text(this,
            isFiltering ? "Try clearing your search or mood filter."
                : "Write about your day, work, feelings, or small moments.\nEverything stays encrypted on this phone.",
            13.5f, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0f);
        s.setGravity(Gravity.CENTER);
        s.setLineSpacing(QuietUi.dp(this, 2), 1.15f);
        s.setPadding(0, QuietUi.dp(this, 8), 0, 0);
        empty.addView(s);
        listContainer.addView(empty);
    }

    // ==================== TAB 2: CALENDAR ====================

    private void renderCalendarTab(List<Entry> entries) {
        Map<String, List<Entry>> byDay = new HashMap<>();
        Calendar tmp = Calendar.getInstance();
        for (Entry e : entries) {
            tmp.setTimeInMillis(e.timestampMs);
            byDay.computeIfAbsent(DiaryStore.dayKey(tmp), k -> new ArrayList<>()).add(e);
        }

        // Month selector card
        LinearLayout calCard = new LinearLayout(this);
        calCard.setOrientation(LinearLayout.VERTICAL);
        calCard.setPadding(QuietUi.dp(this, 12), QuietUi.dp(this, 14), QuietUi.dp(this, 12), QuietUi.dp(this, 14));
        calCard.setBackground(QuietUi.roundRect(QuietUi.COL_CARD, QuietUi.dp(this, 22), QuietUi.dp(this, 1), QuietUi.COL_BORDER));

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setPadding(QuietUi.dp(this, 4), 0, QuietUi.dp(this, 4), QuietUi.dp(this, 14));

        ImageView prev = QuietUi.iconBtn(this, R.drawable.ic_back, QuietUi.COL_TEXT_SEC, "Previous month");
        prev.setPadding(QuietUi.dp(this, 8), QuietUi.dp(this, 8), QuietUi.dp(this, 8), QuietUi.dp(this, 8));
        prev.setOnClickListener(v -> { calMonth.add(Calendar.MONTH, -1); render(); });
        nav.addView(prev, new LinearLayout.LayoutParams(QuietUi.dp(this, 36), QuietUi.dp(this, 36)));

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        titleWrap.setGravity(Gravity.CENTER);
        titleWrap.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView mTitle = QuietUi.text(this, monthFmt.format(calMonth.getTime()), 17, QuietUi.COL_TEXT, QuietUi.bold, -0.01f);
        mTitle.setGravity(Gravity.CENTER);
        titleWrap.addView(mTitle);

        Calendar nowCal = Calendar.getInstance();
        boolean isCurrentMonth = calMonth.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)
            && calMonth.get(Calendar.MONTH) == nowCal.get(Calendar.MONTH);
        if (!isCurrentMonth) {
            TextView jumpToday = QuietUi.text(this, "Jump to today", 11, QuietUi.COL_ACCENT, QuietUi.med, 0.01f);
            jumpToday.setGravity(Gravity.CENTER);
            jumpToday.setPadding(QuietUi.dp(this, 6), QuietUi.dp(this, 2), QuietUi.dp(this, 6), 0);
            jumpToday.setOnClickListener(v -> {
                calMonth = Calendar.getInstance();
                selectedCalDay = Calendar.getInstance();
                render();
            });
            titleWrap.addView(jumpToday);
        }
        nav.addView(titleWrap);

        ImageView next = QuietUi.iconBtn(this, R.drawable.ic_chevron_right, QuietUi.COL_TEXT_SEC, "Next month");
        next.setPadding(QuietUi.dp(this, 8), QuietUi.dp(this, 8), QuietUi.dp(this, 8), QuietUi.dp(this, 8));
        next.setOnClickListener(v -> { calMonth.add(Calendar.MONTH, 1); render(); });
        nav.addView(next, new LinearLayout.LayoutParams(QuietUi.dp(this, 36), QuietUi.dp(this, 36)));
        calCard.addView(nav);

        // Weekday headers (centered, balanced spacing)
        String[] dows = { "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat" };
        LinearLayout dowRow = new LinearLayout(this);
        dowRow.setOrientation(LinearLayout.HORIZONTAL);
        dowRow.setPadding(0, 0, 0, QuietUi.dp(this, 8));
        for (int i = 0; i < dows.length; i++) {
            boolean wknd = (i == 0 || i == 6);
            TextView tv = QuietUi.text(this, dows[i], 10.5f,
                wknd ? Color.rgb(88, 88, 102) : QuietUi.COL_TEXT_DIM, QuietUi.semi, 0.03f);
            tv.setGravity(Gravity.CENTER);
            dowRow.addView(tv, new LinearLayout.LayoutParams(0, QuietUi.dp(this, 22), 1f));
        }
        calCard.addView(dowRow);

        // Hairline divider under weekdays
        View div = new View(this);
        div.setBackgroundColor(Color.rgb(26, 26, 34));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, QuietUi.dp(this, 1));
        divLp.bottomMargin = QuietUi.dp(this, 8);
        calCard.addView(div, divLp);

        // Calendar grid — centered 42x42 rounded pills with fixed dot baseline
        Calendar first = (Calendar) calMonth.clone();
        first.set(Calendar.DAY_OF_MONTH, 1);
        int startOffset = first.get(Calendar.DAY_OF_WEEK) - 1;
        int maxDay = first.getActualMaximum(Calendar.DAY_OF_MONTH);
        String selKey = DiaryStore.dayKey(selectedCalDay);
        String todayKey = DiaryStore.dayKey(nowCal);

        int day = 1;
        int rows = (int) Math.ceil((startOffset + maxDay) / 7.0);
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, QuietUi.dp(this, 2), 0, QuietUi.dp(this, 2));
            for (int c = 0; c < 7; c++) {
                int cellIdx = r * 7 + c;
                FrameLayout slot = new FrameLayout(this);
                LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(0, QuietUi.dp(this, 48), 1f);
                if (cellIdx < startOffset || day > maxDay) {
                    row.addView(slot, slotLp);
                    continue;
                }
                final int dNum = day;
                Calendar dc = (Calendar) first.clone();
                dc.set(Calendar.DAY_OF_MONTH, dNum);
                String dk = DiaryStore.dayKey(dc);
                List<Entry> dayEntries = byDay.get(dk);
                boolean hasEntries = dayEntries != null && !dayEntries.isEmpty();
                boolean isSel = dk.equals(selKey);
                boolean isToday = dk.equals(todayKey);

                LinearLayout pill = new LinearLayout(this);
                pill.setOrientation(LinearLayout.VERTICAL);
                pill.setGravity(Gravity.CENTER);
                if (isSel) {
                    pill.setBackground(QuietUi.roundRect(Color.argb(48, 167, 139, 250), QuietUi.dp(this, 14), QuietUi.dp(this, 1), QuietUi.COL_ACCENT));
                } else if (isToday) {
                    pill.setBackground(QuietUi.roundRect(QuietUi.COL_ELEV, QuietUi.dp(this, 14), QuietUi.dp(this, 1), QuietUi.COL_BORDER_STRONG));
                } else {
                    pill.setBackground(QuietUi.rippleRect(Color.TRANSPARENT, QuietUi.dp(this, 14), 0, 0));
                }

                TextView numTv = QuietUi.text(this, String.valueOf(dNum), 13.5f,
                    isSel ? QuietUi.COL_TEXT : (hasEntries || isToday ? QuietUi.COL_TEXT : QuietUi.COL_TEXT_SEC),
                    (isSel || isToday || hasEntries) ? QuietUi.semi : QuietUi.reg, 0f);
                numTv.setGravity(Gravity.CENTER);
                pill.addView(numTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                // Fixed-height dot row so EVERY date number aligns horizontally!
                LinearLayout dots = new LinearLayout(this);
                dots.setOrientation(LinearLayout.HORIZONTAL);
                dots.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, QuietUi.dp(this, 7));
                dotsLp.topMargin = QuietUi.dp(this, 3);
                if (hasEntries) {
                    int nd = Math.min(3, dayEntries.size());
                    for (int k = 0; k < nd; k++) {
                        View dt = new View(this);
                        dt.setBackground(QuietUi.roundRect(Entry.moodColor(dayEntries.get(k).mood), QuietUi.dp(this, 3), 0, 0));
                        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 5), QuietUi.dp(this, 5));
                        if (k > 0) dLp.leftMargin = QuietUi.dp(this, 3);
                        dots.addView(dt, dLp);
                    }
                } else if (isToday && !isSel) {
                    View dt = new View(this);
                    dt.setBackground(QuietUi.roundRect(QuietUi.COL_ACCENT, QuietUi.dp(this, 2), 0, 0));
                    dots.addView(dt, new LinearLayout.LayoutParams(QuietUi.dp(this, 4), QuietUi.dp(this, 4)));
                }
                pill.addView(dots, dotsLp);

                FrameLayout.LayoutParams pLp = new FrameLayout.LayoutParams(QuietUi.dp(this, 42), QuietUi.dp(this, 44), Gravity.CENTER);
                slot.addView(pill, pLp);
                slot.setOnClickListener(v -> {
                    selectedCalDay = dc;
                    render();
                });
                row.addView(slot, slotLp);
                day++;
            }
            calCard.addView(row);
        }
        listContainer.addView(calCard);

        // Selected day header + entries
        TextView dayHdr = QuietUi.text(this, fullDayFmt.format(selectedCalDay.getTime()), 14, QuietUi.COL_TEXT, QuietUi.semi, 0f);
        dayHdr.setPadding(QuietUi.dp(this, 4), QuietUi.dp(this, 18), 0, QuietUi.dp(this, 10));
        listContainer.addView(dayHdr);

        List<Entry> selEntries = byDay.get(selKey);
        if (selEntries == null || selEntries.isEmpty()) {
            LinearLayout emptyDay = new LinearLayout(this);
            emptyDay.setOrientation(LinearLayout.HORIZONTAL);
            emptyDay.setGravity(Gravity.CENTER_VERTICAL);
            emptyDay.setPadding(QuietUi.dp(this, 16), QuietUi.dp(this, 16), QuietUi.dp(this, 14), QuietUi.dp(this, 16));
            emptyDay.setBackground(QuietUi.roundRect(QuietUi.COL_CARD, QuietUi.dp(this, 16), QuietUi.dp(this, 1), QuietUi.COL_BORDER));
            TextView none = QuietUi.text(this, "No entries on this day", 13.5f, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0f);
            none.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            emptyDay.addView(none);

            TextView writeBtn = QuietUi.text(this, "Write", 12.5f, Color.BLACK, QuietUi.semi, 0.01f);
            writeBtn.setPadding(QuietUi.dp(this, 14), QuietUi.dp(this, 7), QuietUi.dp(this, 14), QuietUi.dp(this, 7));
            writeBtn.setBackground(QuietUi.rippleRect(QuietUi.COL_ACCENT, QuietUi.dp(this, 12), 0, 0));
            writeBtn.setOnClickListener(v -> openEditor(null, selectedCalDay.getTimeInMillis()));
            emptyDay.addView(writeBtn);
            listContainer.addView(emptyDay);
        } else {
            for (Entry e : selEntries) listContainer.addView(makeEntryCard(e));
        }
    }

    // ==================== TAB 3: VAULT, INSIGHTS & BACKUPS ====================

    private void renderVaultTab(List<Entry> entries) {
        // 1. Stats row
        int totalWords = 0;
        int totalPhotos = 0;
        for (Entry e : entries) {
            totalWords += e.wordCount();
            totalPhotos += e.photoIds.size();
        }
        int streak = DiaryStore.computeStreakDays(entries);

        LinearLayout statsRow = new LinearLayout(this);
        statsRow.setOrientation(LinearLayout.HORIZONTAL);
        statsRow.addView(makeStatTile(String.valueOf(entries.size()), "Entries"), statLp(true));
        statsRow.addView(makeStatTile(streak + "d", "Streak"), statLp(true));
        statsRow.addView(makeStatTile(String.valueOf(totalWords), "Words"), statLp(true));
        statsRow.addView(makeStatTile(String.valueOf(totalPhotos), "Photos"), statLp(false));
        listContainer.addView(statsRow);

        // 2. Mood distribution card
        if (!entries.isEmpty()) {
            LinearLayout moodCard = makeSectionCard("Mood rhythm");
            Map<String, Integer> counts = DiaryStore.moodCounts(entries);
            int max = 1;
            for (int v : counts.values()) if (v > max) max = v;
            for (String m : Entry.ALL_MOODS) {
                int c = counts.getOrDefault(m, 0);
                if (c == 0) continue;
                int col = Entry.moodColor(m);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, QuietUi.dp(this, 5), 0, QuietUi.dp(this, 5));

                TextView lbl = QuietUi.text(this, m, 12.5f, QuietUi.COL_TEXT_SEC, QuietUi.med, 0f);
                row.addView(lbl, new LinearLayout.LayoutParams(QuietUi.dp(this, 72), ViewGroup.LayoutParams.WRAP_CONTENT));

                FrameLayout track = new FrameLayout(this);
                track.setBackground(QuietUi.roundRect(QuietUi.COL_ELEV, QuietUi.dp(this, 4), 0, 0));
                LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(0, QuietUi.dp(this, 7), 1f);
                track.setLayoutParams(trLp);
                View fill = new View(this);
                fill.setBackground(QuietUi.roundRect(col, QuietUi.dp(this, 4), 0, 0));
                final float frac = c / (float) max;
                track.post(() -> {
                    int w = track.getWidth();
                    if (w > 0) {
                        ViewGroup.LayoutParams lp = fill.getLayoutParams();
                        lp.width = Math.max(QuietUi.dp(this, 8), Math.round(w * frac));
                        fill.setLayoutParams(lp);
                    }
                });
                track.addView(fill, new FrameLayout.LayoutParams(0, QuietUi.dp(this, 7)));
                row.addView(track);

                TextView num = QuietUi.text(this, String.valueOf(c), 12, QuietUi.COL_TEXT, QuietUi.semi, 0f);
                num.setGravity(Gravity.END);
                row.addView(num, new LinearLayout.LayoutParams(QuietUi.dp(this, 28), ViewGroup.LayoutParams.WRAP_CONTENT));
                moodCard.addView(row);
            }
            listContainer.addView(moodCard);
        }

        // 3. Local AI Reflection card
        LinearLayout aiCard = makeSectionCard("Local AI reflection");
        LinearLayout aiRow = new LinearLayout(this);
        aiRow.setOrientation(LinearLayout.HORIZONTAL);
        aiRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(this);
        dot.setBackground(QuietUi.roundRect(llmOnline ? QuietUi.COL_MINT : QuietUi.COL_TEXT_DIM, QuietUi.dp(this, 4), 0, 0));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(QuietUi.dp(this, 8), QuietUi.dp(this, 8));
        dlp.rightMargin = QuietUi.dp(this, 8);
        aiRow.addView(dot, dlp);
        TextView statusTv = QuietUi.text(this,
            llmOnline ? "Connected · On-device 127.0.0.1:8080" : "Paused · Start llama-server when needed",
            12.5f, llmOnline ? QuietUi.COL_MINT : QuietUi.COL_TEXT_SEC, QuietUi.med, 0f);
        aiRow.addView(statusTv);
        aiCard.addView(aiRow);

        if (!weeklyInsightText.isEmpty()) {
            TextView ins = QuietUi.text(this, weeklyInsightText, 13.5f, QuietUi.COL_TEXT, QuietUi.reg, 0f);
            ins.setLineSpacing(QuietUi.dp(this, 2), 1.18f);
            ins.setPadding(0, QuietUi.dp(this, 10), 0, QuietUi.dp(this, 4));
            aiCard.addView(ins);
        }

        if (!entries.isEmpty()) {
            TextView genBtn = QuietUi.text(this, weeklyBusy ? "Reflecting..." : "Reflect on recent entries", 13, Color.BLACK, QuietUi.semi, 0.01f);
            genBtn.setGravity(Gravity.CENTER);
            genBtn.setPadding(QuietUi.dp(this, 14), QuietUi.dp(this, 11), QuietUi.dp(this, 14), QuietUi.dp(this, 11));
            genBtn.setBackground(QuietUi.roundRect(llmOnline ? QuietUi.COL_ACCENT : QuietUi.COL_ELEV, QuietUi.dp(this, 12), 0, 0));
            genBtn.setTextColor(llmOnline ? Color.BLACK : QuietUi.COL_TEXT_SEC);
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gLp.topMargin = QuietUi.dp(this, 12);
            genBtn.setOnClickListener(v -> {
                if (weeklyBusy) return;
                weeklyBusy = true;
                render();
                LocalReflectClient.weeklyReflection(entries, new LocalReflectClient.TextCallback() {
                    @Override public void onResult(String text, long ms) {
                        runOnUiThread(() -> {
                            weeklyBusy = false;
                            weeklyInsightText = text;
                            llmOnline = true;
                            render();
                        });
                    }
                    @Override public void onError(String message) {
                        runOnUiThread(() -> {
                            weeklyBusy = false;
                            llmOnline = false;
                            Toast.makeText(MainActivity.this, "Local AI server paused", Toast.LENGTH_SHORT).show();
                            render();
                        });
                    }
                });
            });
            aiCard.addView(genBtn, gLp);
        }
        listContainer.addView(aiCard);

        // 4. Security & Privacy card
        LinearLayout secCard = makeSectionCard("Security & privacy");
        secCard.addView(makeInfoRow("Encryption", "AES-256-GCM (Android Keystore)"));
        secCard.addView(makeInfoRow("Screenshots & Recents", "Blocked (FLAG_SECURE)"));
        secCard.addView(makeInfoRow("Cloud / Auto-Backup", "Disabled · 100% offline"));
        secCard.addView(makeInfoRow("Photos", "Stored encrypted in private vault"));

        int timeout = QuietSession.getLockTimeoutSec(this);
        TextView lockToggle = QuietUi.text(this,
            "Auto-lock: " + (timeout == 0 ? "Immediately on exit" : "After 1 minute") + "  ·  Tap to switch",
            12.5f, QuietUi.COL_ACCENT, QuietUi.med, 0f);
        lockToggle.setPadding(QuietUi.dp(this, 12), QuietUi.dp(this, 10), QuietUi.dp(this, 12), QuietUi.dp(this, 10));
        lockToggle.setBackground(QuietUi.roundRect(Color.argb(24, 167, 139, 250), QuietUi.dp(this, 12), 0, 0));
        LinearLayout.LayoutParams ltLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ltLp.topMargin = QuietUi.dp(this, 10);
        lockToggle.setOnClickListener(v -> {
            QuietSession.setLockTimeoutSec(this, timeout == 0 ? 60 : 0);
            render();
        });
        secCard.addView(lockToggle, ltLp);
        listContainer.addView(secCard);

        // 5. Encrypted Backup & Restore card
        LinearLayout bkCard = makeSectionCard("Encrypted backup (.qbackup)");
        TextView bkHint = QuietUi.text(this, "Export all entries & photos into a passphrase-locked file you control. Works across phones.", 12.5f, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0f);
        bkHint.setPadding(0, 0, 0, QuietUi.dp(this, 12));
        bkCard.addView(bkHint);

        LinearLayout bkBtns = new LinearLayout(this);
        bkBtns.setOrientation(LinearLayout.HORIZONTAL);
        bkBtns.addView(makeActionBtn(R.drawable.ic_download, "Export", () -> promptExportPassphrase()), btnLp(true));
        bkBtns.addView(makeActionBtn(R.drawable.ic_upload, "Restore", () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            openingChildEditor = true;
            startActivityForResult(i, REQ_IMPORT);
        }), btnLp(false));
        bkCard.addView(bkBtns);
        listContainer.addView(bkCard);
    }

    private void promptExportPassphrase() {
        Dialog dlg = QuietUi.bottomSheet(this);
        LinearLayout s = QuietUi.sheetRoot(this);
        s.addView(QuietUi.dragHandle(this));
        s.addView(QuietUi.text(this, "Backup passphrase", 19, QuietUi.COL_TEXT, QuietUi.bold, -0.01f));
        TextView sub = QuietUi.text(this, "Choose a passphrase (min 6 characters). You'll need it to restore.", 13, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0f);
        sub.setPadding(0, QuietUi.dp(this, 4), 0, QuietUi.dp(this, 14));
        s.addView(sub);

        EditText p1 = makeSecretInput("Passphrase");
        s.addView(p1);
        EditText p2 = makeSecretInput("Confirm passphrase");
        LinearLayout.LayoutParams p2Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p2Lp.topMargin = QuietUi.dp(this, 8);
        s.addView(p2, p2Lp);

        TextView go = QuietUi.text(this, "Encrypt & choose location", 14.5f, Color.BLACK, QuietUi.semi, 0f);
        go.setGravity(Gravity.CENTER);
        go.setPadding(0, QuietUi.dp(this, 14), 0, QuietUi.dp(this, 14));
        go.setBackground(QuietUi.roundRect(Color.WHITE, QuietUi.dp(this, 14), 0, 0));
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gLp.topMargin = QuietUi.dp(this, 16);
        go.setOnClickListener(v -> {
            String a = p1.getText().toString();
            String b = p2.getText().toString();
            if (a.length() < 6) { Toast.makeText(this, "Use at least 6 characters", Toast.LENGTH_SHORT).show(); return; }
            if (!a.equals(b)) { Toast.makeText(this, "Passphrases don't match", Toast.LENGTH_SHORT).show(); return; }
            try {
                pendingExportBytes = DiaryStore.exportEncryptedBackup(this, QuietSession.getEntries(), a.toCharArray());
                dlg.dismiss();
                String stamp = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/octet-stream");
                intent.putExtra(Intent.EXTRA_TITLE, "quiet-backup-" + stamp + ".qbackup");
                openingChildEditor = true;
                startActivityForResult(intent, REQ_EXPORT);
            } catch (Throwable t) {
                Toast.makeText(this, "Encrypt error: " + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        s.addView(go, gLp);
        QuietUi.showBottomSheet(this, dlg, s);
    }

    private void promptImportPassphrase(Uri uri) {
        Dialog dlg = QuietUi.bottomSheet(this);
        LinearLayout s = QuietUi.sheetRoot(this);
        s.addView(QuietUi.dragHandle(this));
        s.addView(QuietUi.text(this, "Restore backup", 19, QuietUi.COL_TEXT, QuietUi.bold, -0.01f));
        TextView sub = QuietUi.text(this, "Enter the passphrase used when creating this backup.", 13, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0f);
        sub.setPadding(0, QuietUi.dp(this, 4), 0, QuietUi.dp(this, 14));
        s.addView(sub);

        EditText p1 = makeSecretInput("Passphrase");
        s.addView(p1);

        TextView go = QuietUi.text(this, "Decrypt & merge", 14.5f, Color.BLACK, QuietUi.semi, 0f);
        go.setGravity(Gravity.CENTER);
        go.setPadding(0, QuietUi.dp(this, 14), 0, QuietUi.dp(this, 14));
        go.setBackground(QuietUi.roundRect(Color.WHITE, QuietUi.dp(this, 14), 0, 0));
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gLp.topMargin = QuietUi.dp(this, 16);
        go.setOnClickListener(v -> {
            String pass = p1.getText().toString();
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IllegalStateException("Cannot read file");
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                int added = DiaryStore.importEncryptedBackup(this, bos.toByteArray(), pass.toCharArray(), QuietSession.getEntries());
                dlg.dismiss();
                render();
                Toast.makeText(this, "Restored " + added + " new entr" + (added == 1 ? "y" : "ies"), Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                Toast.makeText(this, "Wrong passphrase or invalid file", Toast.LENGTH_LONG).show();
            }
        });
        s.addView(go, gLp);
        QuietUi.showBottomSheet(this, dlg, s);
    }

    private EditText makeSecretInput(String hint) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(QuietUi.COL_TEXT_DIM);
        et.setTextColor(QuietUi.COL_TEXT);
        et.setTypeface(QuietUi.reg);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        et.setPadding(QuietUi.dp(this, 14), QuietUi.dp(this, 12), QuietUi.dp(this, 14), QuietUi.dp(this, 12));
        et.setBackground(QuietUi.roundRect(QuietUi.COL_CARD, QuietUi.dp(this, 13), QuietUi.dp(this, 1), QuietUi.COL_BORDER_STRONG));
        return et;
    }

    private void checkLlmQuietly() {
        LocalReflectClient.checkHealth(online -> runOnUiThread(() -> {
            boolean changed = llmOnline != online;
            llmOnline = online;
            if (changed && currentTab == TAB_VAULT) render();
        }));
    }

    private LinearLayout makeStatTile(String val, String lbl) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(QuietUi.dp(this, 6), QuietUi.dp(this, 14), QuietUi.dp(this, 6), QuietUi.dp(this, 14));
        t.setBackground(QuietUi.roundRect(QuietUi.COL_CARD, QuietUi.dp(this, 16), QuietUi.dp(this, 1), QuietUi.COL_BORDER));
        t.addView(QuietUi.text(this, val, 19, QuietUi.COL_TEXT, QuietUi.bold, -0.01f));
        t.addView(QuietUi.text(this, lbl, 11, QuietUi.COL_TEXT_DIM, QuietUi.med, 0.02f));
        return t;
    }

    private LinearLayout.LayoutParams statLp(boolean marginRight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.bottomMargin = QuietUi.dp(this, 12);
        if (marginRight) lp.rightMargin = QuietUi.dp(this, 8);
        return lp;
    }

    private LinearLayout.LayoutParams btnLp(boolean marginRight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (marginRight) lp.rightMargin = QuietUi.dp(this, 8);
        return lp;
    }

    private LinearLayout makeSectionCard(String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(QuietUi.dp(this, 16), QuietUi.dp(this, 15), QuietUi.dp(this, 16), QuietUi.dp(this, 15));
        c.setBackground(QuietUi.roundRect(QuietUi.COL_CARD, QuietUi.dp(this, 18), QuietUi.dp(this, 1), QuietUi.COL_BORDER));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = QuietUi.dp(this, 12);
        c.setLayoutParams(lp);
        TextView t = QuietUi.text(this, title, 14.5f, QuietUi.COL_TEXT, QuietUi.semi, 0f);
        t.setPadding(0, 0, 0, QuietUi.dp(this, 10));
        c.addView(t);
        return c;
    }

    private View makeInfoRow(String k, String v) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, QuietUi.dp(this, 4), 0, QuietUi.dp(this, 4));
        TextView kt = QuietUi.text(this, k, 12.5f, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0f);
        kt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(kt);
        r.addView(QuietUi.text(this, v, 12, QuietUi.COL_TEXT, QuietUi.med, 0f));
        return r;
    }

    private View makeActionBtn(int iconRes, String label, Runnable onClick) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        b.setPadding(QuietUi.dp(this, 12), QuietUi.dp(this, 12), QuietUi.dp(this, 12), QuietUi.dp(this, 12));
        b.setBackground(QuietUi.rippleRect(QuietUi.COL_ELEV, QuietUi.dp(this, 13), QuietUi.dp(this, 1), QuietUi.COL_BORDER_STRONG));
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(QuietUi.COL_TEXT);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(QuietUi.dp(this, 17), QuietUi.dp(this, 17));
        ilp.rightMargin = QuietUi.dp(this, 8);
        b.addView(iv, ilp);
        b.addView(QuietUi.text(this, label, 13.5f, QuietUi.COL_TEXT, QuietUi.semi, 0f));
        b.setOnClickListener(v -> onClick.run());
        return b;
    }
}
