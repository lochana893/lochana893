# Reel Saver

Android app (7.0+) that saves public Facebook reels and TikTok videos to the phone.

- Share a video to the app, or paste its link.
- Pick a quality, or save only the sound (M4A).
- Saves the clean TikTok stream, without the added watermark. Logos already in an uploaded video stay.
- Downloads over several connections at once.
- Uses the highest-bitrate sound Facebook offers for the reel.
- Video and sound are joined without re-encoding, so nothing is lost.
- Saves to `Movies/ReelSaver` and `Music/ReelSaver`.

Private and friends-only reels are not supported. Only save videos you own or have permission to use.

## Build

Needs JDK 17+ and Android SDK 36.

    ./gradlew :core:test :app:assembleRelease

Set `REELSAVER_KEYSTORE` and `REELSAVER_KEYSTORE_PASSWORD` to sign with the release key (alias `reelsaver`).
Without them the debug key is used. Updates install over an older version only if both use the same key.

To test against Facebook itself:

    REEL_URLS="https://www.facebook.com/reel/..." REEL_OUT=/tmp/reels ./gradlew :core:test --rerun

## Layout

- `core`: link handling, reading the reel page, downloading, and the MP4 joiner. Plain Kotlin.
- `app`: screens, the download service, and saving to the gallery.

If Facebook changes its pages, the code to fix is `ReelExtractor.kt`; for TikTok it is
`TikTokExtractor.kt`.
