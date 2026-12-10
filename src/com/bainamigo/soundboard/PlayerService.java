package com.bainamigo.soundboard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentUris;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Random;

/** The player. Playback lives here, in a mediaPlayback foreground
 *  service — never in the Activity (the fleet rule for ongoing work:
 *  an Activity dies when the user switches away; a service plays on).
 *  The queue is whatever list the face handed over when the user
 *  tapped a track — the full library, or the narrowed list the
 *  search produced. The face reads this class's static state to draw
 *  its now-playing bar; the notification carries the same controls.
 *
 *  Door 1: local files from the device library.
 *  Door 2: podcast episodes, streamed straight from the publisher's
 *  own server. Still no accounts, no keys, no middleman — the queue
 *  is either device tracks (PLAY_LIST) or stream URLs (PLAY_URLS),
 *  and everything downstream of the queue is one code path.
 *  Door 3: live radio — the one exception to that path, played
 *  by the app's own engine (LivePlayer) after the framework
 *  player refused every live stream with error -38. One station
 *  stands outside this service entirely: Wish 107.5, whose HLS
 *  defeated the engine's extractor and drew -38 from every
 *  player tried in here (2026-11-26 evening) while Bisaya Radio
 *  played it on the same phone — it rides WishService, a
 *  transplant of Bisaya Radio's own service (see there). */
public class PlayerService extends Service {

    private static final String CHANNEL = "player";
    public static final String ACTION_PLAY_LIST =
            "com.bainamigo.soundboard.PLAY_LIST";
    public static final String ACTION_PLAY_URLS =
            "com.bainamigo.soundboard.PLAY_URLS";
    public static final String ACTION_TOGGLE =
            "com.bainamigo.soundboard.TOGGLE";
    public static final String ACTION_NEXT =
            "com.bainamigo.soundboard.NEXT";
    public static final String ACTION_PREV =
            "com.bainamigo.soundboard.PREV";
    public static final String ACTION_SEEK =
            "com.bainamigo.soundboard.SEEK";
    public static final String ACTION_STOP =
            "com.bainamigo.soundboard.STOP";

    // State the face reads (written only by this service).
    public static volatile boolean running = false;
    public static volatile boolean playing = false;
    public static volatile boolean shuffle = false;
    public static volatile String nowTitle = "";
    public static volatile String nowArtist = "";
    public static volatile int nowIndex = -1;
    public static volatile int queueSize = 0;
    public static volatile String lastEvent = "idle";

    private MediaPlayer mp;
    private AudioManager am;
    private AudioFocusRequest focusRequest;
    private boolean resumeOnGain = false;

    private long[] ids = new long[0];
    private String[] urls = new String[0];
    private boolean urlMode = false;
    // Live radio plays on the app's own engine (LivePlayer):
    // the framework player refuses every live stream on this
    // device with error -38 — direct from the station, and even
    // re-served clean through a local bridge (both proven
    // 2026-11-26) — while Chrome plays the same stations. Files
    // and podcast episodes keep the framework player, which
    // serves them well.
    private boolean liveMode = false;
    private LivePlayer livePlayer;
    private static volatile LivePlayer liveRef;
    private boolean livePaused = false;
    private int liveGen = 0;
    // The exact address last handed to a player. The error
    // witness names THIS road, so a frame always says which
    // road was walked (corrected 2026-11-26 14:57).
    private String triedUrl = "";
    private String[] titles = new String[0];
    // Witness evidence: a hand-tapped refusal stands still;
    // auto-skips are counted, last error preserved.
    private boolean manualStart = false;
    private int skipCount = 0;
    private String lastSkipError = "";
    private boolean fallbackTried = false;
    private String[] artists = new String[0];
    private final Random rnd = new Random();

    private int qlen() {
        return urlMode ? urls.length : ids.length;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL, "SoundBoard player",
                NotificationManager.IMPORTANCE_LOW));
        startForeground(43, buildNotification());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_STICKY;
        String action = intent.getAction();
        if (ACTION_PLAY_LIST.equals(action)) {
            long[] newIds = intent.getLongArrayExtra("ids");
            String[] newTitles = intent.getStringArrayExtra("titles");
            String[] newArtists = intent.getStringArrayExtra("artists");
            if (newIds != null && newIds.length > 0) {
                ids = newIds;
                urlMode = false;
                liveMode = false;
                titles = newTitles != null ? newTitles : new String[ids.length];
                artists = newArtists != null ? newArtists : new String[ids.length];
                queueSize = ids.length;
                int start = intent.getIntExtra("index", 0);
                manualStart = true;
                playAt(Math.max(0, Math.min(start, ids.length - 1)));
            }
        } else if (ACTION_PLAY_URLS.equals(action)) {
            String[] newUrls = intent.getStringArrayExtra("urls");
            String[] newTitles = intent.getStringArrayExtra("titles");
            String[] newArtists = intent.getStringArrayExtra("artists");
            if (newUrls != null && newUrls.length > 0) {
                urls = newUrls;
                urlMode = true;
                liveMode = intent.getBooleanExtra("live", false);
                titles = newTitles != null ? newTitles : new String[urls.length];
                artists = newArtists != null ? newArtists : new String[urls.length];
                queueSize = urls.length;
                int start = intent.getIntExtra("index", 0);
                manualStart = true;
                playAt(Math.max(0, Math.min(start, urls.length - 1)));
            }
        } else if (ACTION_TOGGLE.equals(action)) {
            toggle();
        } else if (ACTION_NEXT.equals(action)) {
            step(1, true);
        } else if (ACTION_PREV.equals(action)) {
            step(-1, true);
        } else if (ACTION_SEEK.equals(action)) {
            if (mp != null) {
                try {
                    mp.seekTo(intent.getIntExtra("pos", 0));
                } catch (Exception ignored) {
                }
                refreshNotification();
            }
        } else if (ACTION_STOP.equals(action)) {
            stopPlayback();
            stopSelf();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        playing = false;
        SessionCard.release();
        abandonFocus();
        stopLiveEngine();
        if (mp != null) {
            try {
                mp.release();
            } catch (Exception ignored) {
            }
            mp = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------- playback ----------

    private void playAt(int index) {
        if (index < 0 || index >= qlen()) return;
        nowIndex = index;
        fallbackTried = false;
        nowTitle = titles[index] != null ? titles[index] : "";
        nowArtist = artists[index] != null ? artists[index] : "";
        if (WishService.active) {
            Intent wishStop = new Intent(this, WishService.class);
            wishStop.setAction(WishService.ACTION_STOP);
            startService(wishStop);
        }
        if (urlMode && liveMode) {
            startLive(index);
            return;
        }
        stopLiveEngine();
        releasePlayer();
        mp = new MediaPlayer();
        live = mp;
        mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        mp.setOnPreparedListener(p -> {
            if (requestFocus()) {
                p.start();
                playing = true;
                manualStart = false;
                lastEvent = "playing " + clock() + " — " + nowTitle
                        + skipNote();
            } else {
                lastEvent = "audio focus refused " + clock();
            }
            refreshNotification();
        });
        mp.setOnCompletionListener(p -> step(1, false));
        mp.setOnErrorListener((p, what, extra) -> {
            String err = "error " + clock() + " (what=" + what
                    + ", extra=" + extra + ") on " + nowTitle;
            if (urlMode && urls != null && index >= 0
                    && index < urls.length) {
                // The witness names the road the player actually
                // walked: the address handed to the player, with
                // the station it stood for beside it.
                err += " @ " + triedUrl;
            } else if (!urlMode && index >= 0 && index < ids.length) {
                err += probeUri(ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        ids[index]));
                if (liveMode) err += " for " + urls[index];
            }
            if (!urlMode && !fallbackTried) {
                fallbackTried = true;
                startFileFallback(index, err);
            } else if (manualStart) {
                // Hand-tapped refusal: stand still, show why.
                manualStart = false;
                playing = false;
                releasePlayer();
                lastEvent = err;
                refreshNotification();
            } else if (qlen() > 1) {
                skipCount++;
                lastSkipError = err;
                lastEvent = err;
                refreshNotification();
                step(1, false);
            } else {
                // A lone stream or episode that fails must say why
                // on the witness, not die as "queue finished"
                // (field report, 2026-11-26 14:45: "No sound").
                stopPlayback();
                stopSelf();
                lastEvent = err;
            }
            return true;
        });
        try {
            if (urlMode) {
                // A podcast episode: the publisher's own server
                // is the source. No key rides along — none
                // exists. (Live stations never reach this branch;
                // playAt routed them to the app's own engine, or
                // to the dedicated Wish player.)
                triedUrl = urls[index];
                mp.setDataSource(urls[index]);
            } else {
                Uri uri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        ids[index]);
                triedUrl = uri.toString();
                mp.setDataSource(this, uri);
            }
            playing = false;
            lastEvent = "loading " + clock() + " — " + nowTitle;
            mp.prepareAsync();
        } catch (Exception ex) {
            manualStart = false;
            playing = false;
            releasePlayer();
            lastEvent = "cannot open " + clock() + ": "
                    + ex.getClass().getSimpleName() + " on " + nowTitle;
            refreshNotification();
        }
        refreshNotification();
    }

    /** Live radio plays on the app's own engine — see
     *  LivePlayer's header for the -38 evidence. Focus is
     *  requested before the engine starts; its own callbacks
     *  write the playing and error lines on the witness. */
    private void startLive(int index) {
        stopLiveEngine();
        releasePlayer();
        final String url = urls[index];
        final int gen = liveGen;
        triedUrl = url;
        playing = false;
        if (!requestFocus()) {
            lastEvent = "audio focus refused " + clock();
            refreshNotification();
            return;
        }
        lastEvent = "loading " + clock() + " — " + nowTitle
                + " · live engine";
        refreshNotification();
        LivePlayer lp = new LivePlayer(url, new LivePlayer.Listener() {
            @Override
            public void onPlaying() {
                if (gen != liveGen) return;
                playing = true;
                lastEvent = "playing " + clock() + " — " + nowTitle
                        + " · live engine";
                refreshNotification();
            }

            @Override
            public void onError(String message) {
                if (gen != liveGen) return;
                playing = false;
                livePlayer = null;
                liveRef = null;
                lastEvent = "live engine error " + clock() + ": "
                        + message + " @ " + url;
                stopForeground(true);
                stopSelf();
            }

            @Override
            public void onStopped() {
                // A stop the user asked for already wrote its
                // own line on the witness; nothing to add.
            }
        });
        livePlayer = lp;
        liveRef = lp;
        livePaused = false;
        lp.start();
    }

    /** The framework player refused a local file (-38 on
     *  the 80s PARTY MIX specimen: audio/mp4, 171 MB, bytes
     *  present). Route it to the app's own engine — the same
     *  answer live radio got. Once per track; if the engine
     *  also refuses, its exception stands on the witness. */
    private void startFileFallback(final int index,
            final String frameworkErr) {
        releasePlayer();
        final int gen = liveGen;
        android.os.ParcelFileDescriptor pfd;
        try {
            pfd = getContentResolver().openFileDescriptor(
                    ContentUris.withAppendedId(
                            MediaStore.Audio.Media
                                    .EXTERNAL_CONTENT_URI,
                            ids[index]), "r");
        } catch (Exception e) {
            pfd = null;
        }
        if (pfd == null) {
            manualStart = false;
            playing = false;
            lastEvent = frameworkErr;
            refreshNotification();
            return;
        }
        if (!requestFocus()) {
            try { pfd.close(); } catch (Exception ignored) { }
            manualStart = false;
            lastEvent = "audio focus refused " + clock();
            refreshNotification();
            return;
        }
        lastEvent = "framework refused, own engine " + clock()
                + " — " + nowTitle;
        refreshNotification();
        LivePlayer lp = new LivePlayer(pfd,
                new LivePlayer.Listener() {
            @Override public void onPlaying() {
                if (gen != liveGen) return;
                playing = true;
                manualStart = false;
                lastEvent = "playing " + clock() + " — "
                        + nowTitle + " · own engine"
                        + skipNote();
                refreshNotification();
            }
            @Override public void onError(String message) {
                if (gen != liveGen) return;
                playing = false;
                manualStart = false;
                livePlayer = null;
                liveRef = null;
                lastEvent = "own engine also refused "
                        + clock() + ": " + message
                        + " on " + nowTitle;
                refreshNotification();
            }
            @Override public void onStopped() {
                if (gen != liveGen) return;
                step(1, false);
            }
        });
        livePlayer = lp;
        liveRef = lp;
        livePaused = false;
        lp.start();
    }

    private void stopLiveEngine() {
        liveGen++;
        if (livePlayer != null) {
            livePlayer.stop();
            livePlayer = null;
        }
        liveRef = null;
        livePaused = false;
    }

    private void toggle() {
        if (livePlayer != null) {
            livePaused = !livePaused;
            livePlayer.setPaused(livePaused);
            playing = !livePaused;
            lastEvent = livePaused
                    ? "paused " + clock()
                    : "playing " + clock() + " — " + nowTitle
                            + " · live engine";
            refreshNotification();
            return;
        }
        if (mp == null) return;
        try {
            if (mp.isPlaying()) {
                mp.pause();
                playing = false;
                lastEvent = "paused " + clock();
            } else if (requestFocus()) {
                mp.start();
                playing = true;
                lastEvent = "playing " + clock() + " — " + nowTitle;
            }
        } catch (Exception ignored) {
        }
        refreshNotification();
    }

    /** Move in the queue. From a button (manual) the ends wrap;
     *  from completion (auto) the queue ends the service. */
    private void step(int dir, boolean manual) {
        if (qlen() == 0) return;
        int next;
        if (shuffle && dir > 0 && qlen() > 1) {
            do {
                next = rnd.nextInt(qlen());
            } while (next == nowIndex);
        } else {
            next = nowIndex + dir;
        }
        if (next >= qlen()) {
            if (!manual) {
                stopPlayback();
                lastEvent = "queue finished " + clock() + skipNote();
                stopSelf();
                return;
            }
            next = 0;
        }
        if (next < 0) next = qlen() - 1;
        playAt(next);
    }

    /** Name the specimen: mime + bytes behind the library
     *  entry. Ghost entry (file gone) vs format refusal
     *  (bytes present, extractor says -38) in one line. */
    private String probeUri(Uri uri) {
        try {
            String type = getContentResolver().getType(uri);
            android.os.ParcelFileDescriptor pfd =
                    getContentResolver()
                            .openFileDescriptor(uri, "r");
            long len = pfd != null ? pfd.getStatSize() : -1;
            if (pfd != null) pfd.close();
            return " [" + type + ", " + len + " bytes]";
        } catch (Exception e) {
            return " [probe: "
                    + e.getClass().getSimpleName() + "]";
        }
    }

    private String skipNote() {
        if (skipCount == 0) return "";
        String note = " (skipped " + skipCount + " unplayable, last: "
                + lastSkipError + ")";
        skipCount = 0;
        lastSkipError = "";
        return note;
    }

    private void stopPlayback() {
        playing = false;
        SessionCard.release();
        stopLiveEngine();
        abandonFocus();
        releasePlayer();
        lastEvent = "stopped " + clock();
        stopForeground(true);
    }

    private void releasePlayer() {
        if (mp != null) {
            if (live == mp) live = null;
            try {
                mp.release();
            } catch (Exception ignored) {
            }
            mp = null;
        }
    }

    // The live player, held so the face can read progress.
    private static volatile MediaPlayer live;

    // WishService's player, registered there so the face's clock
    // counts the Wish listening too.
    public static volatile MediaPlayer wishRef;

    public static int position() {
        try {
            MediaPlayer wp = wishRef;
            if (wp != null) return wp.getCurrentPosition();
            LivePlayer lp = liveRef;
            if (lp != null) return (int) lp.positionMs();
            return live != null ? live.getCurrentPosition() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public static int duration() {
        try {
            if (wishRef != null) return -1;
            if (liveRef != null) return -1;
            return live != null ? live.getDuration() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------- audio focus ----------

    private final AudioManager.OnAudioFocusChangeListener focusListener =
            change -> {
                if (livePlayer != null) {
                    try {
                        if (change == AudioManager.AUDIOFOCUS_LOSS
                                || change
                                == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                            if (playing) {
                                livePlayer.setPaused(true);
                                livePaused = true;
                                playing = false;
                                resumeOnGain = change
                                        == AudioManager
                                        .AUDIOFOCUS_LOSS_TRANSIENT;
                                lastEvent = "focus lost " + clock()
                                        + " — paused";
                                refreshNotification();
                            }
                        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                            if (resumeOnGain && livePaused) {
                                livePlayer.setPaused(false);
                                livePaused = false;
                                playing = true;
                                resumeOnGain = false;
                                lastEvent = "focus regained " + clock()
                                        + " — resumed";
                                refreshNotification();
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    return;
                }
                if (mp == null) return;
                try {
                    if (change == AudioManager.AUDIOFOCUS_LOSS
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        if (mp.isPlaying()) {
                            mp.pause();
                            playing = false;
                            resumeOnGain =
                                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT;
                            lastEvent = "focus lost " + clock() + " — paused";
                            refreshNotification();
                        }
                    } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                        if (resumeOnGain) {
                            mp.start();
                            playing = true;
                            resumeOnGain = false;
                            lastEvent = "focus regained " + clock() + " — resumed";
                            refreshNotification();
                        }
                    }
                } catch (Exception ignored) {
                }
            };

    private boolean requestFocus() {
        if (am == null) return true;
        if (focusRequest == null) {
            focusRequest = new AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setOnAudioFocusChangeListener(focusListener)
                    .build();
        }
        return am.requestAudioFocus(focusRequest)
                == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonFocus() {
        if (am != null && focusRequest != null) {
            try {
                am.abandonAudioFocusRequest(focusRequest);
            } catch (Exception ignored) {
            }
        }
    }

    // ---------- notification ----------

    private Notification buildNotification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        String text = nowTitle.isEmpty()
                ? "Ready" : nowTitle
                + (nowArtist.isEmpty() ? "" : " — " + nowArtist);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("SoundBoard")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(playing);
        b.addAction(android.R.drawable.ic_media_previous, "Prev",
                actionIntent(ACTION_PREV, 1));
        b.addAction(playing ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play,
                playing ? "Pause" : "Play",
                actionIntent(ACTION_TOGGLE, 2));
        b.addAction(android.R.drawable.ic_media_next, "Next",
                actionIntent(ACTION_NEXT, 3));
        return b.build();
    }

    private PendingIntent actionIntent(String action, int code) {
        Intent i = new Intent(this, PlayerService.class);
        i.setAction(action);
        return PendingIntent.getService(this, code, i,
                PendingIntent.FLAG_IMMUTABLE);
    }

    private void publishCard() {
        if (nowTitle.isEmpty()) return;
        SessionCard.publish(this, nowTitle, nowArtist, playing,
                duration(), position(), new SessionCard.Controls() {
            @Override public void onPlay() { if (!playing) toggle(); }
            @Override public void onPause() { if (playing) toggle(); }
            @Override public void onStop() {
                stopPlayback();
                stopSelf();
            }
            @Override public void onNext() { step(1, true); }
            @Override public void onPrev() { step(-1, true); }
            @Override public void onSeek(long pos) {
                if (mp != null) {
                    try { mp.seekTo((int) pos); }
                    catch (Exception ignored) { }
                    refreshNotification();
                }
            }
        });
    }

    private void refreshNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && running) nm.notify(43, buildNotification());
        publishCard();
    }

    private String clock() {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
    }
}
