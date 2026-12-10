package com.bainamigo.soundboard;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.IOException;
import java.nio.ByteBuffer;

/** The app's own engine for live radio (Door 3's engine room,
 *  2026-11-26).
 *
 *  Why this exists: the framework MediaPlayer refuses every live
 *  stream on this device with error -38 — direct from the station,
 *  and even re-served clean through a local bridge — while it
 *  plays files and podcast episodes without complaint, and while
 *  Chrome plays the same stations at once. The refusal lives in
 *  the player's playback path, so live radio stops asking it.
 *
 *  This engine pulls the stream itself: MediaExtractor reads the
 *  station's answer (its own road in, not the player's),
 *  MediaCodec decodes, AudioTrack speaks. There is no state
 *  machine here that can answer "invalid operation" — and when
 *  something does fail, it fails as a real exception with a
 *  message, which the service puts on the witness.
 *
 *  One thread does the pumping: extract → decode → write. The
 *  write to the track is what paces the loop, the way a needle
 *  paces a record. Stopping sets a flag and stops the track,
 *  which unblocks the write; a thread caught mid-read on a quiet
 *  server ends when the server next speaks.
 *
 *  The track is built from the DECODER'S OUTPUT format, never
 *  from the stream's label (v1.4.2, after Bain's ear caught
 *  "sound is different than original — slow reverb"): AAC+
 *  stations are HE-AAC, whose container label states the core
 *  rate (say 22050) while the decoder outputs the full rate
 *  (44100, stereo unfolded by parametric stereo). A track built
 *  from the label plays that sound at the wrong speed and in
 *  the wrong shape — slow, and phasey like a reverb. So the
 *  track waits for the decoder to declare its true output,
 *  and is rebuilt if the stream changes shape mid-play.
 *
 *  One station does not ride this engine at all: Wish 107.5.
 *  v1.5.0 tried it here, with the browser introduction its
 *  server demands — and the device answered on the witness
 *  (2026-11-26 18:57): "Failed to instantiate extractor" for
 *  its HLS playlist. So Wish rides the framework player inside
 *  PlayerService, which handles HLS natively and carries the
 *  introduction (see PlayerService.wishHeaders()). Every other
 *  station is fetched here exactly as before. */
public class LivePlayer {

    public interface Listener {
        void onPlaying();

        void onError(String message);

        void onStopped();
    }

    private final String url;
    private final android.os.ParcelFileDescriptor pfd;
    private final Listener listener;
    private volatile boolean stopFlag = false;
    private volatile boolean pausedWanted = false;
    private volatile boolean playingFired = false;
    private volatile AudioTrack track;
    private volatile int sampleRate = 0;
    private volatile int channels = 0;
    private Thread thread;

    public LivePlayer(String url, Listener listener) {
        this.url = url;
        this.pfd = null;
        this.listener = listener;
    }

    /** File door: a local track the framework player
     *  refused (-38). Same engine, descriptor instead of
     *  address; EOF here is a clean end, not a cut stream. */
    public LivePlayer(android.os.ParcelFileDescriptor pfd,
            Listener listener) {
        this.url = null;
        this.pfd = pfd;
        this.listener = listener;
    }

    public void start() {
        thread = new Thread(this::run, "live-player");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        stopFlag = true;
        AudioTrack t = track;
        if (t != null) {
            try {
                t.pause();
                t.flush();
            } catch (Exception ignored) {
            }
        }
    }

    public void setPaused(boolean paused) {
        pausedWanted = paused;
        AudioTrack t = track;
        if (t == null) return;
        try {
            if (paused) {
                t.pause();
            } else {
                t.play();
            }
        } catch (Exception ignored) {
        }
    }

    /** Elapsed listening time, from the track's own head. */
    public long positionMs() {
        AudioTrack t = track;
        if (t == null || sampleRate == 0) return 0;
        try {
            return t.getPlaybackHeadPosition() * 1000L / sampleRate;
        } catch (Exception e) {
            return 0;
        }
    }

    /** Build (or rebuild) the speaking track from what the
     *  decoder actually produces. Called on the pump thread. */
    private void openTrack(MediaFormat out) {
        int rate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int ch = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        if (track != null && rate == sampleRate && ch == channels) {
            return;
        }
        if (track != null) {
            try {
                track.stop();
            } catch (Exception ignored) {
            }
            track.release();
            track = null;
        }
        int channelMask = ch == 1
                ? AudioFormat.CHANNEL_OUT_MONO
                : AudioFormat.CHANNEL_OUT_STEREO;
        int minBuffer = AudioTrack.getMinBufferSize(rate,
                channelMask, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(
                                AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(channelMask)
                        .build())
                .setBufferSizeInBytes(
                        Math.max(minBuffer * 4, 65536))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        sampleRate = rate;
        channels = ch;
        if (!pausedWanted) {
            track.play();
        }
        if (!playingFired) {
            playingFired = true;
            listener.onPlaying();
        }
    }

    private void run() {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        String failure = null;
        try {
            if (pfd != null) {
                ex.setDataSource(pfd.getFileDescriptor());
            } else {
                ex.setDataSource(url);
            }
            int audioIndex = -1;
            MediaFormat format = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioIndex = i;
                    format = f;
                    break;
                }
            }
            if (audioIndex < 0 || format == null) {
                throw new IOException("no audio track in the stream");
            }
            ex.selectTrack(audioIndex);
            String mime = format.getString(MediaFormat.KEY_MIME);

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();
            // No track yet: it is built from the decoder's true
            // output format when the codec declares it (the
            // format-changed event below, or the first buffer).

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (!stopFlag) {
                int inIndex = codec.dequeueInputBuffer(10000);
                if (inIndex >= 0) {
                    ByteBuffer in = codec.getInputBuffer(inIndex);
                    int size = ex.readSampleData(in, 0);
                    if (size < 0) {
                        if (pfd != null) break; // file ended clean
                        // A live stream that ends was cut by its
                        // server — say so, don't loop.
                        throw new IOException(
                                "the station ended the stream");
                    }
                    codec.queueInputBuffer(inIndex, 0, size,
                            ex.getSampleTime(), 0);
                    ex.advance();
                }
                int outIndex = codec.dequeueOutputBuffer(info, 10000);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    openTrack(codec.getOutputFormat());
                } else if (outIndex >= 0) {
                    if (track == null) {
                        openTrack(codec.getOutputFormat());
                    }
                    ByteBuffer out = codec.getOutputBuffer(outIndex);
                    if (info.size > 0 && track != null) {
                        byte[] pcm = new byte[info.size];
                        out.position(info.offset);
                        out.limit(info.offset + info.size);
                        out.get(pcm);
                        track.write(pcm, 0, pcm.length);
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                }
            }
        } catch (Exception e) {
            if (!stopFlag) {
                String msg = e.getMessage();
                failure = e.getClass().getSimpleName()
                        + (msg != null && !msg.isEmpty()
                        ? ": " + msg : "");
            }
        } finally {
            if (track != null) {
                try {
                    track.stop();
                } catch (Exception ignored) {
                }
                track.release();
                track = null;
            }
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                codec.release();
            }
            try {
                ex.release();
            } catch (Exception ignored) {
            }
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Exception ignored) {
                }
            }
        }
        if (failure != null) {
            listener.onError(failure);
        } else {
            listener.onStopped();
        }
    }
}
