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
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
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
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Door 2: podcasts, the keyless road.
 *
 *  A podcast is an open RSS feed that a publisher posts for anyone
 *  to fetch — there is no key for it, no account, no gatekeeper.
 *  The specimen (Sound Center) mistook a directory (PodcastIndex)
 *  for the door and handed the user an errand: sign up elsewhere,
 *  beg an API key, paste it in — and on 2026-11-26 the directory
 *  was refusing Gmail signups outright, so its door could not be
 *  opened at all. This face takes the open road instead:
 *    - subscribe by pasting a feed link, fetched directly;
 *    - search through the iTunes search road, which asks for
 *      no key and no account;
 *    - episodes stream from the publisher's own server through
 *      the same PlayerService that plays the local library.
 *  Subscriptions live in one plain file (podcasts.tsv) in the
 *  app's own folder. Nothing else leaves the phone. */
public class PodcastActivity extends Activity {

    private static final int MODE_SUBS = 0;
    private static final int MODE_SEARCH = 1;
    private static final int MODE_EPISODES = 2;

    private static class Pod {
        String title = "";
        String feed = "";
        String art = "";
    }

    private static class Ep {
        String title = "";
        String url = "";
        String date = "";
        long seconds = -1;
    }

    private TextView witnessView;
    private EditText searchField;
    private EditText feedField;
    private Button backButton;
    private TextView modeTitle;
    private LinearLayout listBox;

    private int mode = MODE_SUBS;
    private final List<Pod> subs = new ArrayList<>();
    private final List<Pod> results = new ArrayList<>();
    private Pod currentPod;
    private final List<Ep> episodes = new ArrayList<>();

    private final Map<String, Bitmap> artCache = new HashMap<>();
    private final Set<String> artLoading = new HashSet<>();
    private Bitmap artPlaceholder;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        loadSubs();
        showSubs("Podcasts: " + subs.size() + " subscribed");
    }

    // ---------- face ----------

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        root.setBackgroundColor(Color.rgb(10, 15, 18));

        TextView title = new TextView(this);
        title.setText("Podcasts");
        title.setTextColor(Color.WHITE);
        title.setTextSize(26);
        root.addView(title);

        TextView lede = new TextView(this);
        lede.setText("Straight from the publisher. No keys, no "
                + "accounts, nothing in between.");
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
        searchField.setHint("Search podcasts");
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

        LinearLayout feedRow = new LinearLayout(this);
        feedRow.setOrientation(LinearLayout.HORIZONTAL);
        feedField = new EditText(this);
        feedField.setHint("Or paste a feed link (RSS)");
        feedField.setSingleLine(true);
        feedField.setTextColor(Color.WHITE);
        feedField.setHintTextColor(Color.rgb(130, 145, 155));
        feedRow.addView(feedField, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button addBtn = new Button(this);
        addBtn.setText("Add");
        addBtn.setOnClickListener(v -> addByFeedLink());
        feedRow.addView(addBtn);
        root.addView(feedRow, lp(dp(4)));

        backButton = new Button(this);
        backButton.setText("← All podcasts");
        backButton.setVisibility(View.GONE);
        backButton.setOnClickListener(v ->
                showSubs("Podcasts: " + subs.size() + " subscribed"));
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
        runOnUiThread(() -> witnessView.setText("Podcasts: " + text));
    }

    private String clock() {
        return new SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new Date());
    }

    // ---------- modes ----------

    private void showSubs(String witnessText) {
        mode = MODE_SUBS;
        backButton.setVisibility(View.GONE);
        modeTitle.setText("My podcasts");
        witness(witnessText.replaceFirst("^Podcasts: ", ""));
        renderPods(subs, true);
    }

    private void showSearch(List<Pod> found, String term) {
        mode = MODE_SEARCH;
        results.clear();
        results.addAll(found);
        backButton.setVisibility(View.VISIBLE);
        backButton.setText("← My podcasts");
        modeTitle.setText("Results for “" + term + "” — tap to subscribe");
        renderPods(results, false);
    }

    private void showEpisodes(Pod pod, List<Ep> eps) {
        mode = MODE_EPISODES;
        currentPod = pod;
        episodes.clear();
        episodes.addAll(eps);
        backButton.setVisibility(View.VISIBLE);
        backButton.setText("← All podcasts");
        modeTitle.setText(pod.title);
        listBox.removeAllViews();
        if (eps.isEmpty()) {
            listBox.addView(hintRow("No episodes in this feed."));
            return;
        }
        for (int i = 0; i < eps.size(); i++) {
            final int idx = i;
            Ep e = eps.get(i);
            String sub = e.date;
            if (e.seconds >= 0) {
                sub = (sub.isEmpty() ? "" : sub + " · ") + fmtDur(e.seconds);
            }
            LinearLayout row = makeRow(e.title, sub, pod.art);
            row.setOnClickListener(v -> playEpisode(idx));
            listBox.addView(row, rowLp());
        }
    }

    private void renderPods(List<Pod> pods, boolean mine) {
        listBox.removeAllViews();
        if (pods.isEmpty()) {
            listBox.addView(hintRow(mine
                    ? "No podcasts yet. Search above, or paste a feed "
                    + "link — no keys, no accounts."
                    : "Nothing found."));
            return;
        }
        for (Pod p : pods) {
            LinearLayout row = makeRow(p.title, p.feed, p.art);
            if (mine) {
                TextView x = new TextView(this);
                x.setText("✕");
                x.setTextColor(Color.rgb(200, 120, 120));
                x.setTextSize(17);
                x.setPadding(dp(10), dp(6), dp(4), dp(6));
                x.setOnClickListener(v -> {
                    subs.remove(p);
                    saveSubs();
                    showSubs("removed " + p.title);
                });
                row.addView(x);
                row.setOnClickListener(v -> openPodcast(p));
            } else {
                row.setOnClickListener(v -> subscribe(p));
            }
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

    private LinearLayout makeRow(String title, String sub, String art) {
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
        bindArt(thumb, art);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(15);
        texts.addView(tv);
        TextView sv = new TextView(this);
        sv.setText(sub);
        sv.setTextColor(Color.rgb(140, 155, 165));
        sv.setTextSize(12);
        texts.addView(sv);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    // ---------- actions ----------

    private void subscribe(Pod p) {
        for (Pod s : subs) {
            if (s.feed.equals(p.feed)) {
                witness("already subscribed — " + p.title);
                return;
            }
        }
        subs.add(p);
        saveSubs();
        witness("subscribed " + clock() + " — " + p.title);
    }

    private void addByFeedLink() {
        String link = feedField.getText().toString().trim();
        if (link.isEmpty()) {
            witness("paste a feed link first");
            return;
        }
        if (!link.startsWith("http")) link = "https://" + link;
        final String feedUrl = link;
        witness("fetching the feed…");
        new Thread(() -> {
            try {
                ParsedFeed pf = fetchFeed(feedUrl);
                Pod p = new Pod();
                p.title = pf.title.isEmpty() ? feedUrl : pf.title;
                p.feed = feedUrl;
                p.art = pf.art;
                runOnUiThread(() -> {
                    feedField.setText("");
                    subscribe(p);
                });
            } catch (Exception ex) {
                witness("cannot read that feed — "
                        + ex.getClass().getSimpleName());
            }
        }).start();
    }

    private void doSearch() {
        String term = searchField.getText().toString().trim();
        if (term.isEmpty()) {
            witness("type what to search for first");
            return;
        }
        witness("searching — no key needed…");
        new Thread(() -> {
            try {
                String url = "https://itunes.apple.com/search"
                        + "?media=podcast&limit=25&term="
                        + URLEncoder.encode(term, "UTF-8");
                String json = new String(httpGet(url), "UTF-8");
                JSONArray arr = new JSONObject(json)
                        .optJSONArray("results");
                List<Pod> found = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String feed = o.optString("feedUrl", "");
                        if (feed.isEmpty()) continue;
                        Pod p = new Pod();
                        p.title = o.optString("collectionName",
                                o.optString("trackName", "Podcast"));
                        String artist = o.optString("artistName", "");
                        if (!artist.isEmpty()) {
                            p.title = p.title + " — " + artist;
                        }
                        p.feed = feed;
                        String art = o.optString("artworkUrl100", "");
                        p.art = art.replace("100x100bb.jpg",
                                "600x600bb.jpg");
                        found.add(p);
                    }
                }
                runOnUiThread(() -> {
                    witness(found.size() + " found " + clock());
                    showSearch(found, term);
                });
            } catch (Exception ex) {
                witness("search failed — "
                        + ex.getClass().getSimpleName());
            }
        }).start();
    }

    private void openPodcast(Pod pod) {
        witness("fetching episodes…");
        new Thread(() -> {
            try {
                ParsedFeed pf = fetchFeed(pod.feed);
                if (!pf.art.isEmpty() && pod.art.isEmpty()) {
                    pod.art = pf.art;
                    saveSubs();
                }
                runOnUiThread(() -> {
                    witness(pf.episodes.size() + " episodes, fetched "
                            + clock());
                    showEpisodes(pod, pf.episodes);
                });
            } catch (Exception ex) {
                witness("cannot fetch — "
                        + ex.getClass().getSimpleName());
            }
        }).start();
    }

    private void playEpisode(int index) {
        int n = episodes.size();
        String[] urls = new String[n];
        String[] titles = new String[n];
        String[] artists = new String[n];
        for (int i = 0; i < n; i++) {
            urls[i] = episodes.get(i).url;
            titles[i] = episodes.get(i).title;
            artists[i] = currentPod != null ? currentPod.title : "";
        }
        Intent in = new Intent(this, PlayerService.class);
        in.setAction(PlayerService.ACTION_PLAY_URLS);
        in.putExtra("urls", urls);
        in.putExtra("titles", titles);
        in.putExtra("artists", artists);
        in.putExtra("index", index);
        startService(in);
        witness("sent to the player " + clock());
    }

    @Override
    public void onBackPressed() {
        if (mode != MODE_SUBS) {
            showSubs("Podcasts: " + subs.size() + " subscribed");
        } else {
            super.onBackPressed();
        }
    }

    // ---------- subscriptions file ----------

    private File subsFile() {
        return new File(getFilesDir(), "podcasts.tsv");
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ')
                .trim();
    }

    private void loadSubs() {
        subs.clear();
        File f = subsFile();
        if (!f.exists()) return;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] parts = line.split("\t", -1);
                if (parts.length >= 2 && !parts[1].isEmpty()) {
                    Pod p = new Pod();
                    p.title = parts[0];
                    p.feed = parts[1];
                    p.art = parts.length >= 3 ? parts[2] : "";
                    subs.add(p);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveSubs() {
        try (OutputStreamWriter w = new OutputStreamWriter(
                new FileOutputStream(subsFile()), "UTF-8")) {
            for (Pod p : subs) {
                w.write(clean(p.title) + "\t" + clean(p.feed) + "\t"
                        + clean(p.art) + "\n");
            }
        } catch (Exception ignored) {
        }
    }

    // ---------- network ----------

    private byte[] httpGet(String urlStr) throws Exception {
        HttpURLConnection c = (HttpURLConnection)
                new URL(urlStr).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent", "SoundBoard/1.2 (Android)");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            int total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > 8 * 1024 * 1024) break;
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    private static class ParsedFeed {
        String title = "";
        String art = "";
        List<Ep> episodes = new ArrayList<>();
    }

    /** Reads a podcast feed directly from its publisher. RSS 2.0
     *  (the podcast standard) plus a minimal Atom path. */
    private ParsedFeed fetchFeed(String feedUrl) throws Exception {
        byte[] bytes = httpGet(feedUrl);
        ParsedFeed pf = new ParsedFeed();
        XmlPullParserFactory fac = XmlPullParserFactory.newInstance();
        fac.setNamespaceAware(false);
        XmlPullParser xp = fac.newPullParser();
        xp.setInput(new ByteArrayInputStream(bytes), null);

        boolean inItem = false;
        boolean inImage = false;
        boolean atom = false;
        Ep cur = null;
        String tag = "";
        int ev = xp.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                tag = local(xp.getName());
                if ("feed".equals(tag)) atom = true;
                if ("item".equals(tag) || "entry".equals(tag)) {
                    inItem = true;
                    cur = new Ep();
                } else if ("image".equals(tag) && !inItem) {
                    inImage = true;
                } else if (inItem && cur != null
                        && "enclosure".equals(tag)) {
                    String u = xp.getAttributeValue(null, "url");
                    String type = xp.getAttributeValue(null, "type");
                    if (u != null && (cur.url.isEmpty()
                            || (type != null
                            && type.startsWith("audio")))) {
                        cur.url = u;
                    }
                } else if (inItem && cur != null && "link".equals(tag)) {
                    // Atom enclosure link.
                    String rel = xp.getAttributeValue(null, "rel");
                    String href = xp.getAttributeValue(null, "href");
                    if ("enclosure".equals(rel) && href != null) {
                        cur.url = href;
                    }
                } else if ("image".equals(tag)
                        || "logo".equals(tag)) {
                    String href = xp.getAttributeValue(null, "href");
                    if (href != null && pf.art.isEmpty() && !inItem) {
                        pf.art = href;
                    }
                }
            } else if (ev == XmlPullParser.TEXT) {
                String text = xp.getText() != null
                        ? xp.getText().trim() : "";
                if (!text.isEmpty()) {
                    if (inItem && cur != null) {
                        if ("title".equals(tag) && cur.title.isEmpty()) {
                            cur.title = text;
                        } else if ("pubDate".equals(tag)
                                || "published".equals(tag)
                                || "updated".equals(tag)) {
                            if (cur.date.isEmpty()) {
                                cur.date = shortDate(text);
                            }
                        } else if ("duration".equals(tag)) {
                            cur.seconds = parseDuration(text);
                        }
                    } else if (inImage && "url".equals(tag)) {
                        if (pf.art.isEmpty()) pf.art = text;
                    } else if ("title".equals(tag)
                            && pf.title.isEmpty() && !atom) {
                        pf.title = text;
                    } else if ("title".equals(tag) && atom
                            && pf.title.isEmpty()) {
                        pf.title = text;
                    }
                }
            } else if (ev == XmlPullParser.END_TAG) {
                String end = local(xp.getName());
                if (("item".equals(end) || "entry".equals(end))
                        && cur != null) {
                    if (!cur.url.isEmpty()) {
                        if (cur.title.isEmpty()) {
                            cur.title = "Episode";
                        }
                        pf.episodes.add(cur);
                        if (pf.episodes.size() >= 100) break;
                    }
                    cur = null;
                    inItem = false;
                } else if ("image".equals(end)) {
                    inImage = false;
                }
                tag = "";
            }
            ev = xp.next();
        }
        // Feeds publish newest-first; a series reads the other way.
        // Present the episodes in story order — oldest first — so
        // the list, and the play queue that follows it, walk
        // Episode 1, 2, 3 as they were made. (Field report,
        // 2026-11-26 14:34: "The list is reversed.")
        Collections.reverse(pf.episodes);
        return pf;
    }

    private static String local(String name) {
        if (name == null) return "";
        int i = name.indexOf(':');
        return i >= 0 ? name.substring(i + 1) : name;
    }

    private static String shortDate(String raw) {
        String s = raw.trim();
        return s.length() > 16 ? s.substring(0, 16) : s;
    }

    /** itunes:duration arrives as seconds, MM:SS, or HH:MM:SS. */
    private static long parseDuration(String raw) {
        try {
            String s = raw.trim();
            if (s.isEmpty()) return -1;
            if (!s.contains(":")) return Long.parseLong(s);
            long total = 0;
            for (String part : s.split(":")) {
                total = total * 60 + Long.parseLong(part.trim());
            }
            return total;
        } catch (Exception e) {
            return -1;
        }
    }

    private static String fmtDur(long sec) {
        if (sec < 0) return "";
        long h = sec / 3600;
        long m = (sec % 3600) / 60;
        long s = sec % 60;
        if (h > 0) {
            return h + ":" + String.format(Locale.US, "%02d:%02d", m, s);
        }
        return m + ":" + String.format(Locale.US, "%02d", s);
    }

    // ---------- art ----------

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
