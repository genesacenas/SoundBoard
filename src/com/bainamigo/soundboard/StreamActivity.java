package com.bainamigo.soundboard;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Door 3: streams — live internet radio, incorporated locally.
 *
 *  The directory is Radio Browser, the open community index of
 *  web radio: no API key, no account, no signup — the one door in
 *  the specimen's house that never had a wall, now standing in
 *  this one. Search asks the directory; a kept station is stored
 *  in one plain local file (streams.tsv) and plays from the
 *  station's own server through the same PlayerService as
 *  everything else. A live stream has no end and no position to
 *  resume: it plays until the listener says stop, like radio
 *  always has.
 *
 *  One station is built in, not found (v1.5.0): Wish 107.5,
 *  Metro Manila. The open directory carries no entry for it at
 *  all (checked four ways, 2026-11-26), but the fleet already
 *  held its address — Bisaya Radio has carried the station's
 *  own HLS endpoint since 2026-11-17, and plays it on Bain's
 *  phone since its v1.8 learned the introduction the station's
 *  server demands (see LivePlayer). So Wish stands at the head
 *  of My stations as a house station: always there, nothing to
 *  keep, nothing to remove. It plays through WishService, not
 *  PlayerService (see there for the bisect that put it there). */
public class StreamActivity extends Activity {

    private static final String[] BASES = {
            "https://de1.api.radio-browser.info",
            "https://de2.api.radio-browser.info",
            "https://nl1.api.radio-browser.info",
    };

    static final String WISH_NAME = "Wish 107.5";
    static final String WISH_URL =
            "https://radio.wish1075.com/web/stream/wish.m3u8";
    private static final String WISH_SUB =
            "Metro Manila · built into SoundBoard";

    private static class Station {
        String name = "";
        String url = "";
        String icon = "";
        String sub = "";
    }

    private TextView witnessView;
    private EditText searchField;
    private Button backButton;
    private TextView modeTitle;
    private LinearLayout listBox;

    private boolean showingResults = false;
    private final List<Station> kept = new ArrayList<>();
    private final List<Station> results = new ArrayList<>();

    private final Map<String, Bitmap> artCache = new HashMap<>();
    private final Set<String> artLoading = new HashSet<>();
    private Bitmap artPlaceholder;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        loadKept();
        showKept("Streams: " + kept.size() + " kept");
    }

    // ---------- face ----------

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        root.setBackgroundColor(Color.rgb(10, 15, 18));

        TextView title = new TextView(this);
        title.setText("Streams");
        title.setTextColor(Color.WHITE);
        title.setTextSize(26);
        root.addView(title);

        TextView lede = new TextView(this);
        lede.setText("Live radio, from the open Radio Browser "
                + "directory. No keys, no accounts. Wish 107.5 "
                + "is built in.");
        lede.setTextColor(Color.rgb(170, 180, 190));
        lede.setTextSize(14);
        root.addView(lede, lp(dp(4)));

        witnessView = new TextView(this);
        witnessView.setTextColor(Color.rgb(120, 220, 205));
        witnessView.setTextSize(13);
        root.addView(witnessView, lp(dp(6)));

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchField = new EditText(this);
        searchField.setHint("Search stations, places, styles");
        searchField.setSingleLine(true);
        searchField.setTextColor(Color.WHITE);
        searchField.setHintTextColor(Color.rgb(130, 145, 155));
        searchRow.addView(searchField, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button searchBtn = new Button(this);
        searchBtn.setText("Search");
        searchBtn.setOnClickListener(v -> doSearch());
        searchRow.addView(searchBtn);
        root.addView(searchRow, lp(dp(8)));

        backButton = new Button(this);
        backButton.setText("← My stations");
        backButton.setVisibility(View.GONE);
        backButton.setOnClickListener(v ->
                showKept("Streams: " + kept.size() + " kept"));
        root.addView(backButton, lp(dp(6)));

        modeTitle = new TextView(this);
        modeTitle.setTextColor(Color.WHITE);
        modeTitle.setTextSize(17);
        root.addView(modeTitle, lp(dp(4)));

        ScrollView scroll = new ScrollView(this);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        TextView footer = new TextView(this);
        footer.setText("Developed by Bain Amigo");
        footer.setTextColor(Color.rgb(110, 125, 135));
        footer.setTextSize(12);
        footer.setGravity(Gravity.CENTER);
        root.addView(footer, lp(dp(8)));

        setContentView(root);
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

    private GradientDrawable roundRect(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private void witness(String text) {
        runOnUiThread(() -> witnessView.setText("Streams: " + text));
    }

    private String clock() {
        return new SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new Date());
    }

    // ---------- modes ----------

    private void showKept(String witnessText) {
        showingResults = false;
        backButton.setVisibility(View.GONE);
        modeTitle.setText("My stations");
        witness(witnessText.replaceFirst("^Streams: ", ""));
        listBox.removeAllViews();
        // The house station stands first, always: it is not in
        // the kept file and cannot be removed — it is built in.
        Station wish = new Station();
        wish.name = WISH_NAME;
        wish.url = WISH_URL;
        wish.sub = WISH_SUB;
        LinearLayout wishRow = makeRow(wish);
        wishRow.setOnClickListener(v -> playWish());
        listBox.addView(wishRow, rowLp());
        if (kept.isEmpty()) {
            listBox.addView(hintRow("No stations kept yet. Search "
                    + "above and tap ★ to keep one here — it lives "
                    + "on this phone, not in a cloud."));
            return;
        }
        for (Station s : kept) {
            LinearLayout row = makeRow(s);
            TextView x = new TextView(this);
            x.setText("✕");
            x.setTextColor(Color.rgb(200, 120, 120));
            x.setTextSize(17);
            x.setPadding(dp(10), dp(6), dp(4), dp(6));
            x.setOnClickListener(v -> {
                kept.remove(s);
                saveKept();
                showKept("removed " + s.name);
            });
            row.addView(x);
            row.setOnClickListener(v -> play(s));
            listBox.addView(row, rowLp());
        }
    }

    private void showResults(List<Station> found, String term) {
        showingResults = true;
        results.clear();
        results.addAll(found);
        backButton.setVisibility(View.VISIBLE);
        modeTitle.setText("Results for “" + term + "” — tap to play, "
                + "★ to keep");
        listBox.removeAllViews();
        if (found.isEmpty()) {
            listBox.addView(hintRow("No live stations found."));
            return;
        }
        for (Station s : found) {
            LinearLayout row = makeRow(s);
            TextView star = new TextView(this);
            star.setText("★");
            star.setTextColor(Color.rgb(240, 200, 90));
            star.setTextSize(18);
            star.setPadding(dp(10), dp(6), dp(4), dp(6));
            star.setOnClickListener(v -> keep(s));
            row.addView(star);
            row.setOnClickListener(v -> play(s));
            listBox.addView(row, rowLp());
        }
    }

    private LinearLayout.LayoutParams rowLp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(6);
        return p;
    }

    private TextView hintRow(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.rgb(150, 165, 175));
        t.setTextSize(14);
        t.setPadding(dp(4), dp(10), dp(4), dp(10));
        return t;
    }

    private LinearLayout makeRow(Station s) {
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
        bindArt(thumb, s.icon);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(this);
        tv.setText(s.name);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(15);
        texts.addView(tv);
        TextView sv = new TextView(this);
        sv.setText(s.sub);
        sv.setTextColor(Color.rgb(140, 155, 165));
        sv.setTextSize(12);
        texts.addView(sv);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    // ---------- actions ----------

    private void keep(Station s) {
        for (Station k : kept) {
            if (k.url.equals(s.url)) {
                witness("already kept — " + s.name);
                return;
            }
        }
        kept.add(s);
        saveKept();
        witness("kept " + clock() + " — " + s.name);
    }

    /** Wish rides its own service (see WishService) — the one
     *  shape in which this station has ever played. */
    private void playWish() {
        Intent in = new Intent(this, WishService.class);
        in.setAction(WishService.ACTION_PLAY);
        startService(in);
        witness("sent to the player " + clock() + " — " + WISH_NAME);
    }

    private void play(Station s) {
        Intent in = new Intent(this, PlayerService.class);
        in.setAction(PlayerService.ACTION_PLAY_URLS);
        // Live: the service routes the station to the app's own
        // LivePlayer engine, never the framework player.
        in.putExtra("live", true);
        in.putExtra("urls", new String[]{s.url});
        in.putExtra("titles", new String[]{s.name});
        in.putExtra("artists", new String[]{"Live radio"});
        in.putExtra("index", 0);
        startService(in);
        witness("sent to the player " + clock() + " — " + s.name);
    }

    private void doSearch() {
        String term = searchField.getText().toString().trim();
        if (term.isEmpty()) {
            witness("type what to search for first");
            return;
        }
        witness("asking the open directory…");
        new Thread(() -> {
            try {
                List<Station> found = searchStations("name", term);
                if (found.isEmpty()) {
                    found = searchStations("tag", term);
                }
                if (found.isEmpty()) {
                    found = searchStations("country", term);
                }
                final List<Station> out = found;
                runOnUiThread(() -> {
                    witness(out.size() + " found " + clock());
                    showResults(out, term);
                });
            } catch (Exception ex) {
                witness("search failed — "
                        + ex.getClass().getSimpleName());
            }
        }).start();
    }

    private List<Station> searchStations(String by, String term)
            throws Exception {
        String path = "/json/stations/search?" + by + "="
                + URLEncoder.encode(term, "UTF-8")
                + "&limit=40&hidebroken=true"
                + "&order=votes&reverse=true";
        Exception last = null;
        for (String base : BASES) {
            try {
                String json = new String(httpGet(base + path), "UTF-8");
                JSONArray arr = new JSONArray(json);
                List<Station> out = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String url = o.optString("url_resolved",
                            o.optString("url", ""));
                    if (url.isEmpty()) continue;
                    Station s = new Station();
                    s.name = o.optString("name", "Station").trim();
                    s.url = url;
                    s.icon = o.optString("favicon", "");
                    String country = o.optString("country", "");
                    String tags = o.optString("tags", "");
                    String codec = o.optString("codec", "");
                    int bitrate = o.optInt("bitrate", 0);
                    StringBuilder sb = new StringBuilder();
                    if (!country.isEmpty()) sb.append(country);
                    if (!tags.isEmpty()) {
                        if (sb.length() > 0) sb.append(" · ");
                        sb.append(tags.length() > 40
                                ? tags.substring(0, 40) : tags);
                    }
                    if (!codec.isEmpty()) {
                        if (sb.length() > 0) sb.append(" · ");
                        sb.append(codec);
                        if (bitrate > 0) sb.append(" ").append(bitrate);
                    }
                    s.sub = sb.toString();
                    out.add(s);
                }
                return out;
            } catch (Exception ex) {
                last = ex;
            }
        }
        throw last != null ? last : new Exception("no mirror answered");
    }

    @Override
    public void onBackPressed() {
        if (showingResults) {
            showKept("Streams: " + kept.size() + " kept");
        } else {
            super.onBackPressed();
        }
    }

    // ---------- kept stations file ----------

    private File keptFile() {
        return new File(getFilesDir(), "streams.tsv");
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ')
                .trim();
    }

    private void loadKept() {
        kept.clear();
        File f = keptFile();
        if (!f.exists()) return;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] parts = line.split("\t", -1);
                if (parts.length >= 2 && !parts[1].isEmpty()) {
                    Station s = new Station();
                    s.name = parts[0];
                    s.url = parts[1];
                    s.icon = parts.length >= 3 ? parts[2] : "";
                    s.sub = parts.length >= 4 ? parts[3] : "";
                    kept.add(s);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveKept() {
        try (OutputStreamWriter w = new OutputStreamWriter(
                new FileOutputStream(keptFile()), "UTF-8")) {
            for (Station s : kept) {
                w.write(clean(s.name) + "\t" + clean(s.url) + "\t"
                        + clean(s.icon) + "\t" + clean(s.sub) + "\n");
            }
        } catch (Exception ignored) {
        }
    }

    // ---------- network & art ----------

    private byte[] httpGet(String urlStr) throws Exception {
        HttpURLConnection c = (HttpURLConnection)
                new URL(urlStr).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        // The directory asks clients to name themselves honestly.
        c.setRequestProperty("User-Agent", "SoundBoard/1.3");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            int total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > 4 * 1024 * 1024) break;
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    private void bindArt(ImageView view, String url) {
        view.setTag(url);
        if (url == null || url.isEmpty()) {
            view.setImageBitmap(placeholder());
            return;
        }
        Bitmap cached = artCache.get(url);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        view.setImageBitmap(placeholder());
        synchronized (artLoading) {
            if (!artLoading.add(url)) return;
        }
        new Thread(() -> {
            Bitmap art = null;
            try {
                byte[] bytes = httpGet(url);
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length,
                        bounds);
                int sample = 1;
                while (bounds.outWidth / sample > 384
                        || bounds.outHeight / sample > 384) {
                    sample *= 2;
                }
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = sample;
                art = BitmapFactory.decodeByteArray(bytes, 0,
                        bytes.length, o);
            } catch (Exception ignored) {
            }
            final Bitmap loaded = art;
            synchronized (artLoading) {
                artLoading.remove(url);
            }
            if (loaded != null) {
                artCache.put(url, loaded);
                runOnUiThread(() -> {
                    if (url.equals(view.getTag())) {
                        view.setImageBitmap(loaded);
                    }
                });
            }
        }).start();
    }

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
}
