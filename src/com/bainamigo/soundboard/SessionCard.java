package com.bainamigo.soundboard;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;

/** The public now-playing card. Perch expressed the limit
 *  (2026-12-10): SoundBoard played local tracks while the pill
 *  stayed silent, because this app never published a
 *  MediaSession — the card every player owes the system.
 *  YouTube publishes one; that is why the Budots connected.
 *
 *  One helper, two engines: PlayerService (files, podcast,
 *  live radio) and WishService (Wish 107.5) both publish
 *  through here, so whichever engine plays, Perch, the lock
 *  screen, Bluetooth, and Android's media panel all see the
 *  same card. Controls route back to the owning service. */
final class SessionCard {

    interface Controls {
        void onPlay();
        void onPause();
        void onStop();
        void onNext();
        void onPrev();
        void onSeek(long posMs);
    }

    private static MediaSession session;
    private static Controls controls;

    private SessionCard() {
    }

    static synchronized void publish(Context ctx, String title,
            String artist, boolean playing, long durationMs,
            long positionMs, Controls c) {
        controls = c;
        if (session == null) {
            session = new MediaSession(ctx, "SoundBoard");
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() {
                    if (controls != null) controls.onPlay();
                }
                @Override public void onPause() {
                    if (controls != null) controls.onPause();
                }
                @Override public void onStop() {
                    if (controls != null) controls.onStop();
                }
                @Override public void onSkipToNext() {
                    if (controls != null) controls.onNext();
                }
                @Override public void onSkipToPrevious() {
                    if (controls != null) controls.onPrev();
                }
                @Override public void onSeekTo(long pos) {
                    if (controls != null) controls.onSeek(pos);
                }
            });
            session.setActive(true);
        }
        MediaMetadata.Builder mb = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE,
                        title == null ? "" : title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST,
                        artist == null ? "" : artist);
        if (durationMs > 0) {
            mb.putLong(MediaMetadata.METADATA_KEY_DURATION,
                    durationMs);
        }
        session.setMetadata(mb.build());
        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(playing
                        ? PlaybackState.STATE_PLAYING
                        : PlaybackState.STATE_PAUSED,
                        Math.max(0, positionMs),
                        playing ? 1.0f : 0.0f)
                .build());
    }

    static synchronized void release() {
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        controls = null;
    }
}
