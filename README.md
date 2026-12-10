# SoundBoard

Plays local tracks, podcasts, and streams.

A phone-first music player built with no Gradle, no libraries, and no
accounts: plain Java against the Android framework, built by a shell
script (aapt2 -> javac -> d8 -> zipalign -> apksigner).

## Three doors, one player

1. **Local tracks** — your device library, queued as a list.
2. **Podcasts** — episodes streamed straight from the publisher's own
   server. No accounts, no keys, no middleman.
3. **Live radio** — played by the app's own engine (LivePlayer) after
   the framework player refused every live stream with error -38.
   One station, Wish 107.5, rides its own transplanted service
   (WishService) — see the header comment there for the bisect that
   proved why.

Playback lives in a foreground service, never in an Activity: an
Activity dies when you switch away; a service plays on.

## The now-playing card

SoundBoard publishes a MediaSession (SessionCard) from whichever
engine is playing, so Perch, the lock screen, Bluetooth controls,
and Android's media panel all see the same title, artist, progress,
and transport controls. This door was added after Perch expressed
the limit: the tracks played, but the pill stayed silent, because
the card was never published.

## Build

```
bash build.sh
```

Needs an Android SDK (`ANDROID_HOME`). Output: `build/SoundBoard.apk`.
Signing: set `KEYSTORE_B64` / `KEYSTORE_PASS` / `KEY_ALIAS` /
`KEY_PASS` to sign with your own key; without them the script mints
a throwaway key for study builds.

Developed by Bain Amigo.
