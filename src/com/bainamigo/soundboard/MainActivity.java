package com.bainamigo.soundboard;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The face. One screen, everything on it (the direct style):
 *  library status and the player's witness on top, a type-to-narrow
 *  search pinned under them, the track list in one scrollable
 *  region, and the now-playing bar pinned at the bottom. Tapping a
 *  track hands the DISPLAYED list to the player service as its
 *  queue — narrow the list and the queue narrows with it.
 *
 *  Door 1: the device library only. Podcasts, streams, and cloud
 *  sources are later doors and are not in this build. */
public class MainActivity extends Activity {

    private TextView statusView;
    private TextView witnessView;
    private Button grantButton;
    private EditText searchBox;
    private LinearLayout trackBox;
    private TextView nowTitleView;
    private Button playPauseButton;
    private CheckBox shuffleBox;
    private SeekBar seekBar;
    private TextView timeView;

    private final List<Long> libIds = new ArrayList<>();
    private final List<String> libTitles = new ArrayList<>();
    private final List<String> libArtists = new ArrayList<>();
    private final List<Long> libDurations = new ArrayList<>();

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean dragging = false;

    // Album art: loaded off the UI thread, cached by track id.
    private final Map<Long, Bitmap> artCache = new HashMap<>();
    private final Set<Long> artLoading = new HashSet<>();
    private Bitmap artPlaceholder;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        String crash = App.getAndClearCrash(this);
        if (crash != null) {
            witnessView.setTextColor(Color.rgb(255, 150, 130));
            witnessView.setText("Last crash: "
                    + crash.split("\n")[0]);
        }
        if (hasAudioPermission()) {
            loadLibrary();
        } else {
            grantButton.setVisibility(View.VISIBLE);
            statusView.setText("Audio access not granted yet.");
        }
        ui.post(poll);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(poll);
        super.onDestroy();
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refreshFace();
            ui.postDelayed(this, 500);
        }
    };

    // ---------- UI ----------

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(9, 14, 18));
        root.setPadding(dp(18), dp(16), dp(18), dp(10));

        // No header block (v1.5.4, Bain's order 2026-11-26):
        // the app's name and lede stood at the top claiming
        // space the track list works in. The window opens on
        // the instrument panel — library status and the
        // player's witness — and the list takes the room the
        // header gave back.
        statusView = new TextView(this);
        statusView.setTextColor(Color.WHITE);
        statusView.setTextSize(14);
        root.addView(statusView, lp(dp(10)));

        witnessView = new TextView(this);
        witnessView.setTextColor(Color.rgb(140, 200, 190));
        witnessView.setTextSize(12);
        root.addView(witnessView, lp(dp(2)));

        grantButton = new Button(this);
        grantButton.setText("Grant audio access");
        grantButton.setVisibility(View.GONE);
        grantButton.setOnClickListener(v -> requestPermissions(
                new String[]{Manifest.permission.READ_MEDIA_AUDIO}, 7));
        root.addView(grantButton, lp(dp(8)));

        // Door 2 lives on its own face: podcasts, the keyless road.
        Button podcastsButton = new Button(this);
        podcastsButton.setText("Podcasts");
        podcastsButton.setOnClickListener(v -> startActivity(
                new Intent(this, PodcastActivity.class)));
        root.addView(podcastsButton, lp(dp(8)));

        // Door 3 likewise: live radio streams, kept locally.
        Button streamsButton = new Button(this);
        streamsButton.setText("Streams");
        streamsButton.setOnClickListener(v -> startActivity(
                new Intent(this, StreamActivity.class)));
        root.addView(streamsButton, lp(dp(4)));

        searchBox = new EditText(this);
        searchBox.setHint("Type to narrow the list");
        searchBox.setSingleLine(true);
        searchBox.setTextColor(Color.WHITE);
        searchBox.setHintTextColor(Color.rgb(120, 135, 145));
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                renderTracks();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        root.addView(searchBox, lp(dp(10)));

        trackBox = new LinearLayout(this);
        trackBox.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(trackBox);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        // Now-playing bar, pinned.
        nowTitleView = new TextView(this);
        nowTitleView.setTextColor(Color.rgb(46, 196, 182));
        nowTitleView.setTextSize(15);
        nowTitleView.setText("Nothing playing");
        root.addView(nowTitleView, lp(dp(10)));

        seekBar = new SeekBar(this);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress,
                                          boolean fromUser) {
                if (fromUser && PlayerService.running) {
                    sendAction(PlayerService.ACTION_SEEK, progress);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
            }
        });
        root.addView(seekBar, lp(dp(2)));

        timeView = new TextView(this);
        timeView.setTextColor(Color.rgb(160, 175, 185));
        timeView.setTextSize(12);
        timeView.setText("0:00 / 0:00");
        root.addView(timeView);

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        Button prev = new Button(this);
        prev.setText("⏮ Prev");
        prev.setOnClickListener(v -> sendAction(PlayerService.ACTION_PREV, 0));
        controls.addView(prev);
        playPauseButton = new Button(this);
        playPauseButton.setText("▶ Play");
        playPauseButton.setOnClickListener(
                v -> sendAction(PlayerService.ACTION_TOGGLE, 0));
        LinearLayout.LayoutParams ppLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        ppLp.leftMargin = dp(8);
        ppLp.rightMargin = dp(8);
        controls.addView(playPauseButton, ppLp);
        Button next = new Button(this);
        next.setText("Next ⏭");
        next.setOnClickListener(v -> sendAction(PlayerService.ACTION_NEXT, 0));
        controls.addView(next);
        root.addView(controls, lp(dp(6)));

        // Shuffle is a switch, not a button: a checkbox states it
        // plainly and cannot be squeezed into wrapping its own label
        // (field report, 2026-11-26 13:29 — the four-button row had
        // crushed the Shuffle button into three lines of fragments).
        shuffleBox = new CheckBox(this);
        shuffleBox.setText("Shuffle");
        shuffleBox.setTextColor(Color.WHITE);
        shuffleBox.setTextSize(15);
        shuffleBox.setChecked(PlayerService.shuffle);
        shuffleBox.setOnCheckedChangeListener(
                (v, checked) -> PlayerService.shuffle = checked);
        root.addView(shuffleBox, lp(dp(4)));

        TextView footer = new TextView(this);
        footer.setText("Developed by Bain Amigo");
        footer.setTextColor(Color.rgb(120, 135, 145));
        footer.setTextSize(12);
        footer.setGravity(Gravity.CENTER);
        root.addView(footer, lp(dp(8)));

        setContentView(root);
    }

    private void refreshFace() {
        if (!PlayerService.nowTitle.isEmpty()) {
            nowTitleView.setText(PlayerService.nowTitle
                    + (PlayerService.nowArtist.isEmpty() ? ""
                            : " — " + PlayerService.nowArtist));
        }
        playPauseButton.setText(PlayerService.playing ? "⏸ Pause" : "▶ Play");
        int dur = PlayerService.duration();
        int pos = PlayerService.position();
        if (dur > 0) {
            seekBar.setMax(dur);
            if (!dragging) seekBar.setProgress(pos);
            timeView.setText(fmt(pos) + " / " + fmt(dur));
        } else if (dur < 0) {
            // Live radio has no end to measure against, so the
            // bar rests and the clock simply counts the
            // listening (field frames, 2026-11-26 15:06–15:07:
            // the readout sat at its idle 0:00 / 0:00 while
            // stations played).
            seekBar.setMax(1);
            if (!dragging) seekBar.setProgress(0);
            timeView.setText(fmt(pos) + " · live");
        }
        if (!libIds.isEmpty()) {
            statusView.setText("Library: " + libIds.size() + " tracks"
                    + " · Player: "
                    + (PlayerService.playing ? "playing" : "standing by"));
        }
        if (witnessView.getText().toString().startsWith("Last crash")) {
            // Keep the crash line until the next event overwrites it.
            if (!PlayerService.lastEvent.equals("idle")) {
                witnessView.setTextColor(Color.rgb(140, 200, 190));
                witnessView.setText("Player: " + PlayerService.lastEvent);
            }
        } else {
            witnessView.setText("Player: " + PlayerService.lastEvent);
        }
    }

    // ---------- library ----------

    private boolean hasAudioPermission() {
        return checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 7) {
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                grantButton.setVisibility(View.GONE);
                loadLibrary();
            } else {
                statusView.setText("Audio access denied — "
                        + "the library cannot be read without it.");
            }
        }
    }

    private void loadLibrary() {
        statusView.setText("Reading the library…");
        new Thread(() -> {
            List<Long> ids = new ArrayList<>();
            List<String> titles = new ArrayList<>();
            List<String> artists = new ArrayList<>();
            List<Long> durations = new ArrayList<>();
            Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            String[] cols = {MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION};
            try (Cursor c = getContentResolver().query(uri, cols,
                    MediaStore.Audio.Media.IS_MUSIC + " != 0", null,
                    MediaStore.Audio.Media.TITLE + " ASC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        ids.add(c.getLong(0));
                        titles.add(c.getString(1) != null
                                ? c.getString(1) : "(untitled)");
                        artists.add(c.getString(2) != null
                                ? c.getString(2) : "");
                        durations.add(c.getLong(3));
                    }
                }
            } catch (Exception ex) {
                // The status line reports the empty result below.
            }
            runOnUiThread(() -> {
                libIds.clear();
                libIds.addAll(ids);
                libTitles.clear();
                libTitles.addAll(titles);
                libArtists.clear();
                libArtists.addAll(artists);
                libDurations.clear();
                libDurations.addAll(durations);
                statusView.setText("Library: " + libIds.size() + " tracks"
                        + " · Player: standing by");
                renderTracks();
            });
        }).start();
    }

    // The displayed snapshot — also the queue a tap hands over.
    private long[] dispIds = new long[0];
    private String[] dispTitles = new String[0];
    private String[] dispArtists = new String[0];
    private int dispCount = 0;

    /** Renders the (possibly narrowed) track list into the snapshot
     *  fields above; rows read those fields when tapped, so a tap
     *  always plays the list exactly as it stands on the face. */
    private void renderTracks() {
        trackBox.removeAllViews();
        String q = searchBox.getText().toString().trim().toLowerCase();
        long[] ids = new long[libIds.size()];
        String[] titles = new String[libIds.size()];
        String[] artists = new String[libIds.size()];
        int n = 0;
        for (int i = 0; i < libIds.size(); i++) {
            String t = libTitles.get(i);
            String a = libArtists.get(i);
            if (!q.isEmpty() && !(t.toLowerCase().contains(q)
                    || a.toLowerCase().contains(q))) {
                continue;
            }
            ids[n] = libIds.get(i);
            titles[n] = t;
            artists[n] = a;
            n++;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            row.setBackground(roundRect(Color.rgb(16, 26, 32), dp(10)));

            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(roundRect(Color.rgb(22, 38, 46), dp(8)));
            thumb.setClipToOutline(true);
            LinearLayout.LayoutParams thLp = new LinearLayout.LayoutParams(
                    dp(52), dp(52));
            thLp.rightMargin = dp(12);
            row.addView(thumb, thLp);
            bindArt(thumb, libIds.get(i));

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView tv = new TextView(this);
            tv.setText(t);
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(16);
            texts.addView(tv);
            TextView av = new TextView(this);
            av.setText((a.isEmpty() ? "" : a + " · ")
                    + fmt(libDurations.get(i).intValue()));
            av.setTextColor(Color.rgb(140, 155, 165));
            av.setTextSize(13);
            texts.addView(av);
            row.addView(texts, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            final int index = n - 1;
            row.setOnClickListener(v -> playDisplayed(index));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(6);
            trackBox.addView(row, rLp);
        }
        dispIds = ids;
        dispTitles = titles;
        dispArtists = artists;
        dispCount = n;
        if (n == 0 && !libIds.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("No track matches.");
            none.setTextColor(Color.rgb(160, 175, 185));
            trackBox.addView(none, lp(dp(8)));
        }
    }

    /** Shows a track's art in its row: the cached bitmap if held,
     *  the placeholder while it loads (or if the file carries no
     *  art). Loading happens off the UI thread through the system's
     *  own thumbnail reader; the view is tagged with the track id so
     *  a late bitmap never lands in a row that has moved on. */
    private void bindArt(ImageView view, long trackId) {
        view.setTag(trackId);
        Bitmap cached = artCache.get(trackId);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        view.setImageBitmap(placeholder());
        synchronized (artLoading) {
            if (!artLoading.add(trackId)) return;
        }
        new Thread(() -> {
            Bitmap art = null;
            try {
                Uri uri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        trackId);
                art = getContentResolver().loadThumbnail(
                        uri, new Size(160, 160), null);
            } catch (Exception ex) {
                // No art in the file — the placeholder stands.
            }
            final Bitmap loaded = art;
            synchronized (artLoading) {
                artLoading.remove(trackId);
            }
            if (loaded != null) {
                artCache.put(trackId, loaded);
                runOnUiThread(() -> {
                    Object tag = view.getTag();
                    if (tag != null && (Long) tag == trackId) {
                        view.setImageBitmap(loaded);
                    }
                });
            }
        }).start();
    }

    /** The standing image for a track with no art of its own:
     *  a dark tile with a single teal note, drawn once. */
    private Bitmap placeholder() {
        if (artPlaceholder != null) return artPlaceholder;
        Bitmap b = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.rgb(22, 38, 46));
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.rgb(46, 196, 182));
        p.setTextSize(84);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText("♪", 80, 108, p);
        artPlaceholder = b;
        return b;
    }

    private void playDisplayed(int index) {
        long[] qIds = new long[dispCount];
        String[] qTitles = new String[dispCount];
        String[] qArtists = new String[dispCount];
        System.arraycopy(dispIds, 0, qIds, 0, dispCount);
        System.arraycopy(dispTitles, 0, qTitles, 0, dispCount);
        System.arraycopy(dispArtists, 0, qArtists, 0, dispCount);
        Intent i = new Intent(this, PlayerService.class);
        i.setAction(PlayerService.ACTION_PLAY_LIST);
        i.putExtra("ids", qIds);
        i.putExtra("titles", qTitles);
        i.putExtra("artists", qArtists);
        i.putExtra("index", index);
        startForegroundService(i);
    }

    private void sendAction(String action, int seekPos) {
        // The Play/Pause button reaches Wish in its own service
        // while Wish is the one playing.
        if (PlayerService.ACTION_TOGGLE.equals(action)
                && WishService.active) {
            Intent w = new Intent(this, WishService.class);
            w.setAction(WishService.ACTION_TOGGLE);
            startService(w);
            return;
        }
        if (!PlayerService.running) return;
        Intent i = new Intent(this, PlayerService.class);
        i.setAction(action);
        if (PlayerService.ACTION_SEEK.equals(action)) {
            i.putExtra("pos", seekPos);
        }
        startService(i);
    }

    // ---------- helpers ----------

    private static String fmt(int ms) {
        int s = Math.max(0, ms) / 1000;
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    private GradientDrawable roundRect(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private LinearLayout.LayoutParams lp(int topMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = topMargin;
        return p;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
