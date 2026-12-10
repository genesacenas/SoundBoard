package com.bainamigo.soundboard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Wish 107.5's own service — a near-verbatim transplant of
 *  Bisaya Radio's PlayService, the one house where this station
 *  plays. The bisect that built it (2026-11-26 evening): the
 *  station's address and introduction are identical everywhere,
 *  and Bisaya Radio plays it on Bain's phone (proven 2026-11-17,
 *  re-proven 19:04 tonight) — while inside PlayerService it drew
 *  error -38 three ways: through the app's own engine (the
 *  extractor cannot instantiate its HLS playlist), through the
 *  service's modern framework player, and through that player
 *  rebuilt to Bisaya's exact posture. Even a clean-room tap
 *  (both apps force-stopped, Wish first) refused at 19:15. What
 *  had never been transplanted was the SERVICE itself: Bisaya's
 *  is born fresh at the tap, raises its foreground inside play,
 *  and dies when the stream ends; PlayerService is long-lived
 *  and raises its foreground at creation. So Wish gets Bisaya's
 *  service shape whole, in this package, holding one station.
 *
 *  The face still reads PlayerService's statics, so this service
 *  mirrors its witness lines and playing state there, and
 *  registers its player as PlayerService.wishRef so the face's
 *  clock counts the listening. */
public class WishService extends Service {

    static final String ACTION_PLAY =
            "com.bainamigo.soundboard.wish.PLAY";
    static final String ACTION_STOP =
            "com.bainamigo.soundboard.wish.STOP";
    static final String ACTION_TOGGLE =
            "com.bainamigo.soundboard.wish.TOGGLE";

    /** True while this service holds the Wish player. */
    static volatile boolean active = false;

    private MediaPlayer player;
    private static final int NOTIF_ID = 44;
    private static final String CHANNEL = "wish_player";

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm =
                    (NotificationManager) getSystemService(
                            NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "Wish 107.5 playback",
                    NotificationManager.IMPORTANCE_LOW));
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopPlayback();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_TOGGLE.equals(intent.getAction())) {
            toggle();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_PLAY.equals(intent.getAction())) {
            play();
        }
        return START_NOT_STICKY;
    }

    private void play() {
        // One sound at a time: still the main player first.
        if (PlayerService.running) {
            Intent stop = new Intent(this, PlayerService.class);
            stop.setAction(PlayerService.ACTION_STOP);
            startService(stop);
        }
        releasePlayer();
        active = true;
        PlayerService.nowTitle = StreamActivity.WISH_NAME;
        PlayerService.nowArtist = "Live radio";
        PlayerService.playing = false;
        PlayerService.lastEvent = "loading " + clock() + " — "
                + StreamActivity.WISH_NAME + " · house player";
        goForeground("Connecting...");
        player = new MediaPlayer();
        PlayerService.wishRef = player;
        player.setAudioStreamType(AudioManager.STREAM_MUSIC);
        player.setWakeMode(getApplicationContext(),
                PowerManager.PARTIAL_WAKE_LOCK);
        try {
            player.setDataSource(getApplicationContext(),
                    Uri.parse(StreamActivity.WISH_URL), wishHeaders());
        } catch (IOException e) {
            PlayerService.lastEvent = "cannot open " + clock()
                    + " — " + StreamActivity.WISH_NAME;
            releasePlayer();
            active = false;
            stopForeground(true);
            stopSelf();
            return;
        }
        player.setOnPreparedListener(mp -> {
            mp.start();
            PlayerService.playing = true;
            PlayerService.lastEvent = "playing " + clock() + " — "
                    + StreamActivity.WISH_NAME + " · house player";
            goForeground("Playing");
        });
        player.setOnErrorListener((mp, what, extra) -> {
            PlayerService.lastEvent = "error " + clock()
                    + " (what=" + what + ", extra=" + extra + ") on "
                    + StreamActivity.WISH_NAME + " @ "
                    + StreamActivity.WISH_URL;
            PlayerService.playing = false;
            releasePlayer();
            active = false;
            stopForeground(true);
            stopSelf();
            return true;
        });
        player.setOnCompletionListener(mp -> {
            PlayerService.lastEvent = "the station ended the stream "
                    + clock() + " — " + StreamActivity.WISH_NAME;
            PlayerService.playing = false;
            releasePlayer();
            active = false;
            stopForeground(true);
            stopSelf();
        });
        player.prepareAsync();
    }

    private void toggle() {
        if (player == null) return;
        try {
            if (player.isPlaying()) {
                player.pause();
                PlayerService.playing = false;
                PlayerService.lastEvent = "paused " + clock();
            } else {
                player.start();
                PlayerService.playing = true;
                PlayerService.lastEvent = "playing " + clock() + " — "
                        + StreamActivity.WISH_NAME + " · house player";
            }
        } catch (Exception ignored) {
        }
    }

    /** The introduction Wish 107.5 demands — Bisaya Radio
     *  v1.8's proven recipe, unchanged: a Chrome User-Agent and
     *  the station's own Referer. Its server refuses strangers
     *  (HTTP 418 to a plain fetch) and answers a browser
     *  arriving from the station's own site. */
    private static Map<String, String> wishHeaders() {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent",
                "Mozilla/5.0 (Linux; Android 14; SM-A166U) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) "
                + "Chrome/130.0.0.0 Mobile Safari/537.36");
        h.put("Referer", "https://www.wish1075.com/");
        return h;
    }

    private void publishCard() {
        SessionCard.publish(this, StreamActivity.WISH_NAME,
                "Live radio", PlayerService.playing, -1, 0,
                new SessionCard.Controls() {
            @Override public void onPlay() {
                if (!PlayerService.playing) toggle();
            }
            @Override public void onPause() {
                if (PlayerService.playing) toggle();
            }
            @Override public void onStop() {
                stopPlayback();
                stopForeground(true);
                stopSelf();
            }
            @Override public void onNext() { }
            @Override public void onPrev() { }
            @Override public void onSeek(long pos) { }
        });
    }

    private void goForeground(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0,
                open, PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, WishService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1,
                stop, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("SoundBoard")
                .setContentText(StreamActivity.WISH_NAME
                        + " - " + text)
                .setContentIntent(content)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        "STOP", stopPi)
                .setOngoing(true);
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, n);
        }
        publishCard();
    }

    private void stopPlayback() {
        SessionCard.release();
        releasePlayer();
        active = false;
        PlayerService.playing = false;
        PlayerService.lastEvent = "stopped " + clock();
    }

    private void releasePlayer() {
        if (player != null) {
            if (PlayerService.wishRef == player) {
                PlayerService.wishRef = null;
            }
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            player.release();
            player = null;
        }
    }

    @Override
    public void onDestroy() {
        releasePlayer();
        active = false;
        PlayerService.playing = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private String clock() {
        return new SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new Date());
    }
}
