package com.custom.quietdiary;

import android.Manifest;
import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Distraction-free encrypted diary entry editor:
 * - FLAG_SECURE (no screenshots or Recents leak)
 * - Auto-date (tappable to change for past days)
 * - Mood + tags (+ custom tag)
 * - Private AES-256-GCM encrypted photo attachments & full-screen viewer
 * - Offline-preferred Voice-to-Entry dictation (SpeechRecognizer + waveform)
 * - On-device Local AI "Reflect" panel (suggested mood, tags, 1-line summary & question)
 */
public class EditorActivity extends Activity {
    private static final int REQ_MIC = 4001;
    private static final int REQ_PHOTO = 4002;
    private static final int REQ_SPEECH_FALLBACK = 4003;

    private Entry entry;
    private boolean isNew = false;
    private boolean dirty = false;
    private boolean pickingExternal = false;
    private boolean returningToMain = false;

    private TextView datePill;
    private EditText titleInput;
    private EditText bodyInput;
    private TextView wordCountTv;
    private LinearLayout moodRow;
    private LinearLayout tagRow;
    private LinearLayout photoStrip;
    private LinearLayout reflectCard;
    private LinearLayout voicePanel;
    private TextView voiceStatus;
    private TextView voiceTranscript;
    private final View[] waveBars = new View[5];
    private SpeechRecognizer speechRecognizer;
    private boolean isListening = false;
    private boolean reflectBusy = false;
    private int animTick = 0;

    private final SimpleDateFormat dateFmt = new SimpleDateFormat("EEE, dd MMM yyyy  ·  HH:mm", Locale.getDefault());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(QuietUi.COL_BG);
        getWindow().setNavigationBarColor(QuietUi.COL_BG);
        getWindow().getDecorView().setBackgroundColor(QuietUi.COL_BG);
        QuietUi.ensureFonts(this);

        if (!QuietSession.isUnlocked(this)) {
            finish();
            return;
        }

        String eid = getIntent().getStringExtra("entry_id");
        if (eid != null) {
            Entry existing = QuietSession.findById(eid);
            if (existing != null) {
                entry = existing;
            }
        }
        if (entry == null) {
            entry = new Entry();
            isNew = true;
            long preset = getIntent().getLongExtra("preset_date_ms", 0L);
            if (preset > 0L) {
                Calendar c = Calendar.getInstance();
                Calendar p = Calendar.getInstance();
                p.setTimeInMillis(preset);
                c.set(p.get(Calendar.YEAR), p.get(Calendar.MONTH), p.get(Calendar.DAY_OF_MONTH));
                entry.timestampMs = c.getTimeInMillis();
            }
        }

        setContentView(buildUi());
        refreshMeta();
    }

    @Override
    protected void onResume() {
        super.onResume();
        pickingExternal = false;
        if (!QuietSession.isUnlocked(this)) {
            finish();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (isListening) cancelVoice();
        saveQuietly(false);
        if (!pickingExternal && !returningToMain && QuietSession.getLockTimeoutSec(this) == 0) {
            QuietSession.lock();
        }
    }

    @Override
    public void onBackPressed() {
        returningToMain = true;
        saveQuietly(true);
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        destroyRecognizer();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoice();
        } else if (requestCode == REQ_MIC) {
            Toast.makeText(this, "Mic permission required", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_PHOTO && data.getData() != null) {
            Uri uri = data.getData();
            Toast.makeText(this, "Encrypting photo...", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    String pid = DiaryStore.saveEncryptedPhoto(this, uri);
                    runOnUiThread(() -> {
                        entry.photoIds.add(pid);
                        dirty = true;
                        refreshPhotos();
                        saveQuietly(false);
                        Toast.makeText(this, "Photo saved to private vault", Toast.LENGTH_SHORT).show();
                    });
                } catch (Throwable t) {
                    runOnUiThread(() -> Toast.makeText(this, "Could not add photo: " + t.getMessage(), Toast.LENGTH_SHORT).show());
                }
            }).start();
        } else if (requestCode == REQ_SPEECH_FALLBACK) {
            ArrayList<String> res = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (res != null && !res.isEmpty()) appendDictation(res.get(0));
        }
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(QuietUi.COL_BG);
        int baseH = QuietUi.dp(this, 16);
        root.setPadding(baseH, QuietUi.dp(this, 10), baseH, QuietUi.dp(this, 10));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets sys = insets.getInsets(
                android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout()
            );
            android.graphics.Insets ime = insets.getInsets(android.view.WindowInsets.Type.ime());
            int bot = Math.max(sys.bottom, ime.bottom);
            v.setPadding(baseH + sys.left, QuietUi.dp(this, 10) + sys.top, baseH + sys.right, QuietUi.dp(this, 10) + bot);
            return insets;
        });

        // Top toolbar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, 0, 0, QuietUi.dp(this, 10));

        ImageView backBtn = QuietUi.iconBtn(this, R.drawable.ic_back, QuietUi.COL_TEXT, "Back");
        backBtn.setOnClickListener(v -> {
            returningToMain = true;
            saveQuietly(true);
            finish();
        });
        bar.addView(backBtn, new LinearLayout.LayoutParams(QuietUi.dp(this, 40), QuietUi.dp(this, 40)));

        View sp = new View(this);
        sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        bar.addView(sp);

        if (!isNew) {
            ImageView delBtn = QuietUi.iconBtn(this, R.drawable.ic_trash, QuietUi.COL_DANGER, "Delete entry");
            delBtn.setOnClickListener(v -> confirmDelete());
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 40), QuietUi.dp(this, 40));
            dLp.rightMargin = QuietUi.dp(this, 8);
            bar.addView(delBtn, dLp);
        }

        TextView saveBtn = QuietUi.text(this, "Save", 13.5f, Color.BLACK, QuietUi.semi, 0.01f);
        saveBtn.setPadding(QuietUi.dp(this, 16), QuietUi.dp(this, 9), QuietUi.dp(this, 16), QuietUi.dp(this, 9));
        saveBtn.setBackground(new RippleDrawable(
            ColorStateList.valueOf(Color.argb(30, 0, 0, 0)),
            QuietUi.roundRect(Color.WHITE, QuietUi.dp(this, 14), 0, 0),
            null
        ));
        saveBtn.setOnClickListener(v -> {
            returningToMain = true;
            saveQuietly(true);
            finish();
        });
        bar.addView(saveBtn);
        root.addView(bar);

        // Main scroll area
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(QuietUi.dp(this, 2), QuietUi.dp(this, 4), QuietUi.dp(this, 2), QuietUi.dp(this, 24));

        // Date/time pill + word count
        LinearLayout metaTop = new LinearLayout(this);
        metaTop.setOrientation(LinearLayout.HORIZONTAL);
        metaTop.setGravity(Gravity.CENTER_VERTICAL);
        datePill = QuietUi.text(this, "", 12, QuietUi.COL_TEXT_SEC, QuietUi.med, 0.02f);
        datePill.setPadding(QuietUi.dp(this, 11), QuietUi.dp(this, 6), QuietUi.dp(this, 11), QuietUi.dp(this, 6));
        datePill.setBackground(QuietUi.roundRect(QuietUi.COL_CARD, QuietUi.dp(this, 12), QuietUi.dp(this, 1), QuietUi.COL_BORDER));
        datePill.setOnClickListener(v -> pickDateTime());
        metaTop.addView(datePill);
        View mSp = new View(this);
        mSp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        metaTop.addView(mSp);
        wordCountTv = QuietUi.text(this, "", 11.5f, QuietUi.COL_TEXT_DIM, QuietUi.reg, 0.01f);
        metaTop.addView(wordCountTv);
        body.addView(metaTop);

        // Title input
        titleInput = new EditText(this);
        titleInput.setHint("Title (optional)");
        titleInput.setHintTextColor(QuietUi.COL_TEXT_DIM);
        titleInput.setTextColor(QuietUi.COL_TEXT);
        titleInput.setTypeface(QuietUi.bold);
        titleInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        titleInput.setBackgroundColor(Color.TRANSPARENT);
        titleInput.setText(entry.title);
        titleInput.setSingleLine(true);
        titleInput.setPadding(0, QuietUi.dp(this, 16), 0, QuietUi.dp(this, 6));
        titleInput.addTextChangedListener(dirtyWatcher);
        body.addView(titleInput);

        // Body editor
        bodyInput = new EditText(this);
        bodyInput.setHint("How was your day? What's on your mind? Write freely...");
        bodyInput.setHintTextColor(QuietUi.COL_TEXT_DIM);
        bodyInput.setTextColor(Color.rgb(232, 232, 238));
        bodyInput.setTypeface(QuietUi.reg);
        bodyInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        bodyInput.setLineSpacing(QuietUi.dp(this, 4), 1.18f);
        bodyInput.setGravity(Gravity.TOP | Gravity.START);
        bodyInput.setMinLines(8);
        bodyInput.setBackgroundColor(Color.TRANSPARENT);
        bodyInput.setText(entry.body);
        bodyInput.setPadding(0, QuietUi.dp(this, 4), 0, QuietUi.dp(this, 16));
        bodyInput.addTextChangedListener(dirtyWatcher);
        body.addView(bodyInput);

        // Local AI Reflect panel (shown when generated or previously saved)
        reflectCard = new LinearLayout(this);
        reflectCard.setOrientation(LinearLayout.VERTICAL);
        reflectCard.setPadding(QuietUi.dp(this, 14), QuietUi.dp(this, 13), QuietUi.dp(this, 14), QuietUi.dp(this, 13));
        reflectCard.setBackground(QuietUi.roundRect(Color.rgb(18, 16, 26), QuietUi.dp(this, 16), QuietUi.dp(this, 1), Color.argb(120, 167, 139, 250)));
        LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rfLp.bottomMargin = QuietUi.dp(this, 14);
        reflectCard.setLayoutParams(rfLp);
        body.addView(reflectCard);
        refreshReflectCard(null, null);

        // Photo attachments strip
        photoStrip = new LinearLayout(this);
        photoStrip.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView photoScroll = new HorizontalScrollView(this);
        photoScroll.setHorizontalScrollBarEnabled(false);
        photoScroll.addView(photoStrip);
        body.addView(photoScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Mood selector
        TextView mLbl = QuietUi.text(this, "HOW IT FELT", 10.5f, QuietUi.COL_TEXT_DIM, QuietUi.semi, 0.12f);
        mLbl.setPadding(0, QuietUi.dp(this, 4), 0, QuietUi.dp(this, 8));
        body.addView(mLbl);
        HorizontalScrollView moodScroll = new HorizontalScrollView(this);
        moodScroll.setHorizontalScrollBarEnabled(false);
        moodRow = new LinearLayout(this);
        moodRow.setOrientation(LinearLayout.HORIZONTAL);
        moodScroll.addView(moodRow);
        body.addView(moodScroll);

        // Tag selector
        TextView tLbl = QuietUi.text(this, "TAGS", 10.5f, QuietUi.COL_TEXT_DIM, QuietUi.semi, 0.12f);
        tLbl.setPadding(0, QuietUi.dp(this, 16), 0, QuietUi.dp(this, 8));
        body.addView(tLbl);
        HorizontalScrollView tagScroll = new HorizontalScrollView(this);
        tagScroll.setHorizontalScrollBarEnabled(false);
        tagRow = new LinearLayout(this);
        tagRow.setOrientation(LinearLayout.HORIZONTAL);
        tagScroll.addView(tagRow);
        body.addView(tagScroll);

        scroll.addView(body);
        root.addView(scroll);

        // Live voice panel (shown while listening)
        voicePanel = buildVoicePanel();
        voicePanel.setVisibility(View.GONE);
        root.addView(voicePanel);

        // Bottom serene tool dock (Voice | Photo | Local AI Reflect)
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setPadding(QuietUi.dp(this, 8), QuietUi.dp(this, 7), QuietUi.dp(this, 8), QuietUi.dp(this, 7));
        dock.setBackground(QuietUi.roundRect(QuietUi.COL_CARD, QuietUi.dp(this, 22), QuietUi.dp(this, 1), QuietUi.COL_BORDER_STRONG));
        LinearLayout.LayoutParams dkLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dkLp.topMargin = QuietUi.dp(this, 6);

        dock.addView(makeDockBtn(R.drawable.ic_mic, "Speak", QuietUi.COL_TEXT, this::toggleVoice), dockLp(true));
        dock.addView(makeDockBtn(R.drawable.ic_image, "Photo", QuietUi.COL_TEXT, this::pickPhoto), dockLp(true));
        dock.addView(makeDockBtn(R.drawable.ic_sparkles, "Reflect", QuietUi.COL_ACCENT, this::runLocalReflect), dockLp(false));
        root.addView(dock, dkLp);

        return root;
    }

    private LinearLayout.LayoutParams dockLp(boolean rightMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (rightMargin) lp.rightMargin = QuietUi.dp(this, 6);
        return lp;
    }

    private View makeDockBtn(int iconRes, String label, int tint, Runnable onClick) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        b.setPadding(QuietUi.dp(this, 8), QuietUi.dp(this, 10), QuietUi.dp(this, 8), QuietUi.dp(this, 10));
        b.setBackground(QuietUi.rippleRect(QuietUi.COL_ELEV, QuietUi.dp(this, 15), 0, 0));
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(tint);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(QuietUi.dp(this, 17), QuietUi.dp(this, 17));
        ilp.rightMargin = QuietUi.dp(this, 6);
        b.addView(iv, ilp);
        b.addView(QuietUi.text(this, label, 12.5f, tint, QuietUi.semi, 0.01f));
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private LinearLayout buildVoicePanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setBackground(QuietUi.roundRect(Color.rgb(20, 17, 26), QuietUi.dp(this, 18), QuietUi.dp(this, 1), Color.argb(140, 167, 139, 250)));
        p.setPadding(QuietUi.dp(this, 14), QuietUi.dp(this, 12), QuietUi.dp(this, 14), QuietUi.dp(this, 10));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.bottomMargin = QuietUi.dp(this, 6);
        p.setLayoutParams(pLp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout wave = new LinearLayout(this);
        wave.setOrientation(LinearLayout.HORIZONTAL);
        wave.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 34), QuietUi.dp(this, 22));
        wLp.rightMargin = QuietUi.dp(this, 10);
        for (int i = 0; i < waveBars.length; i++) {
            View bar = new View(this);
            bar.setBackground(QuietUi.roundRect(QuietUi.COL_ACCENT, QuietUi.dp(this, 2), 0, 0));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 3), QuietUi.dp(this, 7));
            bLp.rightMargin = QuietUi.dp(this, 3);
            wave.addView(bar, bLp);
            waveBars[i] = bar;
        }
        top.addView(wave, wLp);

        voiceStatus = QuietUi.text(this, "Listening...", 12.5f, QuietUi.COL_ACCENT, QuietUi.semi, 0f);
        voiceStatus.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(voiceStatus);

        TextView doneBtn = QuietUi.text(this, "Done", 12, Color.BLACK, QuietUi.semi, 0f);
        doneBtn.setPadding(QuietUi.dp(this, 12), QuietUi.dp(this, 5), QuietUi.dp(this, 12), QuietUi.dp(this, 5));
        doneBtn.setBackground(QuietUi.roundRect(QuietUi.COL_ACCENT, QuietUi.dp(this, 12), 0, 0));
        doneBtn.setOnClickListener(v -> stopVoice());
        top.addView(doneBtn);
        p.addView(top);

        voiceTranscript = QuietUi.text(this, "Speak naturally — words will append to your entry.", 13, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0f);
        voiceTranscript.setPadding(0, QuietUi.dp(this, 8), 0, 0);
        p.addView(voiceTranscript);
        return p;
    }

    private final TextWatcher dirtyWatcher = new TextWatcher() {
        @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
        @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
            dirty = true;
            updateWordCount();
        }
        @Override public void afterTextChanged(Editable s) {}
    };

    private void refreshMeta() {
        datePill.setText(dateFmt.format(new Date(entry.timestampMs)));
        updateWordCount();
        refreshMoods();
        refreshTags();
        refreshPhotos();
    }

    private void updateWordCount() {
        String txt = (titleInput.getText().toString() + " " + bodyInput.getText().toString()).trim();
        int wc = txt.isEmpty() ? 0 : txt.split("\\s+").length;
        wordCountTv.setText(wc == 0 ? "" : wc + (wc == 1 ? " word" : " words"));
    }

    private void refreshMoods() {
        moodRow.removeAllViews();
        for (String m : Entry.ALL_MOODS) {
            boolean act = m.equals(entry.mood);
            TextView pill = QuietUi.pill(this, "●  " + m, Entry.moodColor(m), act);
            pill.setOnClickListener(v -> {
                entry.mood = m;
                dirty = true;
                refreshMoods();
            });
            moodRow.addView(pill);
        }
    }

    private void refreshTags() {
        tagRow.removeAllViews();
        Set<String> all = new LinkedHashSet<>();
        for (String t : Entry.DEFAULT_TAGS) all.add(t);
        all.addAll(entry.tags);
        for (String t : all) {
            boolean act = entry.tags.contains(t);
            TextView pill = QuietUi.pill(this, t, QuietUi.COL_ACCENT, act);
            pill.setOnClickListener(v -> {
                if (entry.tags.contains(t)) entry.tags.remove(t);
                else entry.tags.add(t);
                dirty = true;
                refreshTags();
            });
            tagRow.addView(pill);
        }
        TextView addTag = QuietUi.pill(this, "+ Custom", QuietUi.COL_TEXT_SEC, false);
        addTag.setOnClickListener(v -> showAddTagDialog());
        tagRow.addView(addTag);
    }

    private void showAddTagDialog() {
        Dialog dlg = QuietUi.bottomSheet(this);
        LinearLayout s = QuietUi.sheetRoot(this);
        s.addView(QuietUi.dragHandle(this));
        s.addView(QuietUi.text(this, "Add custom tag", 18, QuietUi.COL_TEXT, QuietUi.bold, 0f));
        EditText et = new EditText(this);
        et.setHint("e.g. Travel, Family, Ideas...");
        et.setHintTextColor(QuietUi.COL_TEXT_DIM);
        et.setTextColor(QuietUi.COL_TEXT);
        et.setTypeface(QuietUi.med);
        et.setSingleLine(true);
        et.setPadding(QuietUi.dp(this, 14), QuietUi.dp(this, 12), QuietUi.dp(this, 14), QuietUi.dp(this, 12));
        et.setBackground(QuietUi.roundRect(QuietUi.COL_CARD, QuietUi.dp(this, 13), QuietUi.dp(this, 1), QuietUi.COL_BORDER_STRONG));
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eLp.topMargin = QuietUi.dp(this, 12);
        s.addView(et, eLp);
        TextView ok = QuietUi.text(this, "Add tag", 14, Color.BLACK, QuietUi.semi, 0f);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(0, QuietUi.dp(this, 13), 0, QuietUi.dp(this, 13));
        ok.setBackground(QuietUi.roundRect(Color.WHITE, QuietUi.dp(this, 13), 0, 0));
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        oLp.topMargin = QuietUi.dp(this, 12);
        ok.setOnClickListener(v -> {
            String t = et.getText().toString().trim();
            if (!t.isEmpty() && !entry.tags.contains(t)) {
                entry.tags.add(t);
                dirty = true;
                refreshTags();
            }
            dlg.dismiss();
        });
        s.addView(ok, oLp);
        QuietUi.showBottomSheet(this, dlg, s);
    }

    private void refreshPhotos() {
        photoStrip.removeAllViews();
        View parent = (View) photoStrip.getParent();
        if (entry.photoIds.isEmpty()) {
            parent.setVisibility(View.GONE);
            return;
        }
        parent.setVisibility(View.VISIBLE);
        parent.setPadding(0, 0, 0, QuietUi.dp(this, 14));
        for (int i = 0; i < entry.photoIds.size(); i++) {
            final String pid = entry.photoIds.get(i);
            FrameLayout card = new FrameLayout(this);
            card.setBackground(QuietUi.roundRect(QuietUi.COL_ELEV, QuietUi.dp(this, 14), 0, 0));
            card.setClipToOutline(true);

            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Bitmap bmp = DiaryStore.loadEncryptedPhoto(this, pid, 360);
            if (bmp != null) iv.setImageBitmap(bmp);
            card.addView(iv, new FrameLayout.LayoutParams(QuietUi.dp(this, 88), QuietUi.dp(this, 88)));
            card.setOnClickListener(v -> showFullPhoto(pid));

            ImageView rm = new ImageView(this);
            rm.setImageResource(R.drawable.ic_close);
            rm.setColorFilter(Color.WHITE);
            rm.setPadding(QuietUi.dp(this, 5), QuietUi.dp(this, 5), QuietUi.dp(this, 5), QuietUi.dp(this, 5));
            rm.setBackground(QuietUi.roundRect(Color.argb(175, 0, 0, 0), QuietUi.dp(this, 12), 0, 0));
            FrameLayout.LayoutParams rLp = new FrameLayout.LayoutParams(QuietUi.dp(this, 22), QuietUi.dp(this, 22), Gravity.TOP | Gravity.END);
            rLp.topMargin = QuietUi.dp(this, 5);
            rLp.rightMargin = QuietUi.dp(this, 5);
            rm.setOnClickListener(v -> {
                entry.photoIds.remove(pid);
                DiaryStore.deletePhoto(this, pid);
                dirty = true;
                refreshPhotos();
                saveQuietly(false);
            });
            card.addView(rm, rLp);

            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 88), QuietUi.dp(this, 88));
            cLp.rightMargin = QuietUi.dp(this, 8);
            photoStrip.addView(card, cLp);
        }
    }

    private void showFullPhoto(String pid) {
        Bitmap bmp = DiaryStore.loadEncryptedPhoto(this, pid, 0);
        if (bmp == null) return;
        Dialog d = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        if (d.getWindow() != null) {
            d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        }
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(bmp);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackgroundColor(Color.BLACK);
        iv.setOnClickListener(v -> d.dismiss());
        d.setContentView(iv);
        d.show();
    }

    private void refreshReflectCard(String suggestedMood, List<String> suggestedTags) {
        reflectCard.removeAllViews();
        if (entry.aiSummary.isEmpty() && entry.aiPrompt.isEmpty() && suggestedMood == null) {
            reflectCard.setVisibility(View.GONE);
            return;
        }
        reflectCard.setVisibility(View.VISIBLE);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        ImageView ic = new ImageView(this);
        ic.setImageResource(R.drawable.ic_sparkles);
        ic.setColorFilter(QuietUi.COL_ACCENT);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(QuietUi.dp(this, 16), QuietUi.dp(this, 16));
        ilp.rightMargin = QuietUi.dp(this, 7);
        hdr.addView(ic, ilp);
        hdr.addView(QuietUi.text(this, "Local reflection", 12, QuietUi.COL_ACCENT, QuietUi.semi, 0.02f));
        reflectCard.addView(hdr);

        if (!entry.aiSummary.isEmpty()) {
            TextView s = QuietUi.text(this, entry.aiSummary, 13.5f, QuietUi.COL_TEXT, QuietUi.reg, 0f);
            s.setLineSpacing(QuietUi.dp(this, 2), 1.15f);
            s.setPadding(0, QuietUi.dp(this, 8), 0, 0);
            reflectCard.addView(s);
        }
        if (!entry.aiPrompt.isEmpty()) {
            TextView q = QuietUi.text(this, entry.aiPrompt, 13, Color.rgb(196, 181, 253), QuietUi.med, 0f);
            q.setLineSpacing(QuietUi.dp(this, 2), 1.15f);
            q.setPadding(0, QuietUi.dp(this, 7), 0, 0);
            reflectCard.addView(q);
        }
        if (suggestedMood != null || (suggestedTags != null && !suggestedTags.isEmpty())) {
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, QuietUi.dp(this, 10), 0, 0);
            if (suggestedMood != null && !suggestedMood.equals(entry.mood)) {
                TextView mp = QuietUi.pill(this, "Set mood: " + suggestedMood, Entry.moodColor(suggestedMood), true);
                mp.setOnClickListener(v -> {
                    entry.mood = suggestedMood;
                    dirty = true;
                    refreshMoods();
                    Toast.makeText(this, "Mood set to " + suggestedMood, Toast.LENGTH_SHORT).show();
                });
                row.addView(mp);
            }
            if (suggestedTags != null) {
                for (String tg : suggestedTags) {
                    if (entry.tags.contains(tg)) continue;
                    TextView tp = QuietUi.pill(this, "+ " + tg, QuietUi.COL_ACCENT, false);
                    tp.setOnClickListener(v -> {
                        if (!entry.tags.contains(tg)) {
                            entry.tags.add(tg);
                            dirty = true;
                            refreshTags();
                            tp.setVisibility(View.GONE);
                        }
                    });
                    row.addView(tp);
                }
            }
            hs.addView(row);
            reflectCard.addView(hs);
        }
    }

    private void runLocalReflect() {
        String title = titleInput.getText().toString().trim();
        String body = bodyInput.getText().toString().trim();
        if (body.length() < 12 && title.length() < 8) {
            Toast.makeText(this, "Write a couple lines first so Quiet can reflect", Toast.LENGTH_SHORT).show();
            return;
        }
        if (reflectBusy) return;
        reflectBusy = true;
        Toast.makeText(this, "Reflecting locally on device...", Toast.LENGTH_SHORT).show();

        LocalReflectClient.analyzeEntry(title, body, new LocalReflectClient.ReflectCallback() {
            @Override public void onResult(LocalReflectClient.Reflection r) {
                runOnUiThread(() -> {
                    reflectBusy = false;
                    entry.aiSummary = r.summary;
                    entry.aiPrompt = r.question;
                    dirty = true;
                    refreshReflectCard(r.mood, r.tags);
                    saveQuietly(false);
                });
            }
            @Override public void onError(String message) {
                runOnUiThread(() -> {
                    reflectBusy = false;
                    // Offline rule-based tag suggestion fallback!
                    List<String> tags = LocalReflectClient.suggestTags(title + " " + body);
                    if (!tags.isEmpty()) {
                        refreshReflectCard(null, tags);
                        Toast.makeText(EditorActivity.this, "Local AI paused — suggested tags via rules", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(EditorActivity.this, "Local AI server paused — start llama-server for reflections", Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void pickDateTime() {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(entry.timestampMs);
        new DatePickerDialog(this, android.R.style.Theme_DeviceDefault_Dialog_Alert, (dp, y, m, d) -> {
            c.set(y, m, d);
            new TimePickerDialog(this, android.R.style.Theme_DeviceDefault_Dialog_Alert, (tp, hh, mm) -> {
                c.set(Calendar.HOUR_OF_DAY, hh);
                c.set(Calendar.MINUTE, mm);
                entry.timestampMs = c.getTimeInMillis();
                dirty = true;
                datePill.setText(dateFmt.format(new Date(entry.timestampMs)));
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show();
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show();
    }

    private void pickPhoto() {
        pickingExternal = true;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(i, REQ_PHOTO);
    }

    // ==================== VOICE DICTATION ====================

    private void toggleVoice() {
        if (isListening) {
            stopVoice();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, REQ_MIC);
            return;
        }
        startVoice();
    }

    private void startVoice() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            pickingExternal = true;
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault());
            startActivityForResult(i, REQ_SPEECH_FALLBACK);
            return;
        }
        try {
            destroyRecognizer();
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
            speechRecognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) { voiceStatus.setText("Listening..."); }
                @Override public void onBeginningOfSpeech() { voiceStatus.setText("Hearing you..."); }
                @Override public void onRmsChanged(float rmsdB) {
                    animTick++;
                    float norm = Math.max(0f, Math.min(1f, (rmsdB + 2f) / 10f));
                    for (int i = 0; i < waveBars.length; i++) {
                        float phase = (float) Math.abs(Math.sin((animTick * 0.55) + i * 0.9));
                        int hDp = Math.round(6 + (15 * norm * (0.4f + 0.6f * phase)));
                        ViewGroup.LayoutParams lp = waveBars[i].getLayoutParams();
                        lp.height = QuietUi.dp(EditorActivity.this, hDp);
                        waveBars[i].setLayoutParams(lp);
                    }
                }
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() { voiceStatus.setText("Finishing..."); }
                @Override public void onError(int error) {
                    finishVoiceUi();
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        Toast.makeText(EditorActivity.this, "Didn't catch that", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(EditorActivity.this, "Voice unavailable — check offline speech pack", Toast.LENGTH_SHORT).show();
                    }
                }
                @Override public void onResults(Bundle results) {
                    finishVoiceUi();
                    ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches != null && !matches.isEmpty()) appendDictation(matches.get(0));
                }
                @Override public void onPartialResults(Bundle partialResults) {
                    ArrayList<String> p = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (p != null && !p.isEmpty() && !p.get(0).trim().isEmpty()) {
                        voiceTranscript.setText(p.get(0));
                        voiceTranscript.setTextColor(QuietUi.COL_TEXT);
                    }
                }
                @Override public void onEvent(int eventType, Bundle params) {}
            });

            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault());
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());

            isListening = true;
            voiceStatus.setText("Listening...");
            voiceTranscript.setText("Speak freely — words append into your entry.");
            voiceTranscript.setTextColor(QuietUi.COL_TEXT_SEC);
            voicePanel.setVisibility(View.VISIBLE);
            speechRecognizer.startListening(intent);
        } catch (Throwable t) {
            finishVoiceUi();
            Toast.makeText(this, "Could not start mic", Toast.LENGTH_SHORT).show();
        }
    }

    private void appendDictation(String spoken) {
        String s = spoken == null ? "" : spoken.trim();
        if (s.isEmpty()) return;
        String cur = bodyInput.getText().toString();
        String sep = (cur.isEmpty() || cur.endsWith("\n") || cur.endsWith(" ")) ? "" : " ";
        bodyInput.setText(cur + sep + s);
        bodyInput.setSelection(bodyInput.getText().length());
        dirty = true;
    }

    private void stopVoice() {
        if (speechRecognizer != null) {
            try { speechRecognizer.stopListening(); } catch (Throwable ignored) {}
        }
        voiceStatus.setText("Finishing...");
    }

    private void cancelVoice() {
        if (speechRecognizer != null) {
            try { speechRecognizer.cancel(); } catch (Throwable ignored) {}
        }
        finishVoiceUi();
    }

    private void finishVoiceUi() {
        isListening = false;
        voicePanel.setVisibility(View.GONE);
    }

    private void destroyRecognizer() {
        if (speechRecognizer != null) {
            try { speechRecognizer.cancel(); speechRecognizer.destroy(); } catch (Throwable ignored) {}
            speechRecognizer = null;
        }
    }

    private void saveQuietly(boolean showToast) {
        if (!QuietSession.isUnlocked(this)) return;
        String t = titleInput.getText().toString().trim();
        String b = bodyInput.getText().toString().trim();
        if (isNew && t.isEmpty() && b.isEmpty() && entry.photoIds.isEmpty()) {
            return;
        }
        if (!dirty && !isNew) return;
        entry.title = t;
        entry.body = b;
        entry.updatedAtMs = System.currentTimeMillis();
        List<Entry> list = QuietSession.getEntries();
        if (isNew) {
            list.add(entry);
            isNew = false;
        }
        try {
            DiaryStore.save(this, list);
            dirty = false;
            if (showToast) Toast.makeText(this, "Saved securely", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            Toast.makeText(this, "Save failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void confirmDelete() {
        Dialog dlg = QuietUi.bottomSheet(this);
        LinearLayout s = QuietUi.sheetRoot(this);
        s.setGravity(Gravity.CENTER_HORIZONTAL);
        s.addView(QuietUi.dragHandle(this));

        // Soft circular danger emblem
        FrameLayout emblem = new FrameLayout(this);
        emblem.setBackground(QuietUi.roundRect(Color.argb(32, 239, 68, 68), QuietUi.dp(this, 26), QuietUi.dp(this, 1), Color.argb(90, 239, 68, 68)));
        ImageView ic = new ImageView(this);
        ic.setImageResource(R.drawable.ic_trash);
        ic.setColorFilter(Color.rgb(248, 113, 113));
        int p = QuietUi.dp(this, 14);
        ic.setPadding(p, p, p, p);
        emblem.addView(ic, new FrameLayout.LayoutParams(QuietUi.dp(this, 52), QuietUi.dp(this, 52)));
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(QuietUi.dp(this, 52), QuietUi.dp(this, 52));
        eLp.bottomMargin = QuietUi.dp(this, 16);
        s.addView(emblem, eLp);

        TextView title = QuietUi.text(this, "Delete this entry?", 20, QuietUi.COL_TEXT, QuietUi.bold, -0.015f);
        title.setGravity(Gravity.CENTER);
        s.addView(title);

        String detail = entry.photoIds.isEmpty()
            ? "This will permanently erase the encrypted entry from your vault. This can't be undone."
            : "This will permanently erase the entry and " + entry.photoIds.size()
                + " encrypted photo" + (entry.photoIds.size() == 1 ? "" : "s") + ". This can't be undone.";
        TextView msg = QuietUi.text(this, detail, 13.5f, QuietUi.COL_TEXT_SEC, QuietUi.reg, 0f);
        msg.setGravity(Gravity.CENTER);
        msg.setLineSpacing(QuietUi.dp(this, 2), 1.18f);
        msg.setPadding(QuietUi.dp(this, 8), QuietUi.dp(this, 8), QuietUi.dp(this, 8), QuietUi.dp(this, 22));
        s.addView(msg);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView cancel = QuietUi.text(this, "Cancel", 14.5f, QuietUi.COL_TEXT, QuietUi.semi, 0.005f);
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(QuietUi.rippleRect(Color.rgb(30, 30, 38), QuietUi.dp(this, 16), QuietUi.dp(this, 1), Color.rgb(52, 52, 66)));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, QuietUi.dp(this, 48), 1f);
        cLp.rightMargin = QuietUi.dp(this, 10);
        cancel.setOnClickListener(v -> dlg.dismiss());
        row.addView(cancel, cLp);

        TextView del = QuietUi.text(this, "Delete", 14.5f, Color.WHITE, QuietUi.semi, 0.005f);
        del.setGravity(Gravity.CENTER);
        del.setBackground(new RippleDrawable(
            ColorStateList.valueOf(Color.argb(45, 255, 255, 255)),
            QuietUi.roundRect(Color.rgb(220, 38, 38), QuietUi.dp(this, 16), 0, 0),
            null
        ));
        del.setOnClickListener(v -> {
            for (String pid : entry.photoIds) DiaryStore.deletePhoto(this, pid);
            QuietSession.getEntries().remove(entry);
            try { DiaryStore.save(this, QuietSession.getEntries()); } catch (Throwable ignored) {}
            dirty = false;
            returningToMain = true;
            dlg.dismiss();
            finish();
        });
        row.addView(del, new LinearLayout.LayoutParams(0, QuietUi.dp(this, 48), 1f));
        s.addView(row);

        QuietUi.showBottomSheet(this, dlg, s);
    }
}
