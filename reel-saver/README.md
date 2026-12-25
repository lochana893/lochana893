# Reel Saver

Android app (7.0+) that saves public Facebook reels, TikTok videos and YouTube videos to the phone.

- Share a video to the app, or paste its link.
- Saves the photos of public TikTok and Facebook posts in full size, to Pictures/ReelSaver.
- Downloads copied links by itself, one after another, and keeps a list of past downloads.
- Tap links in the keyboard's clipboard to queue several. Android lets an app read only the last copied text, and only while it is open.
- Or pick a quality, or save only the sound (M4A).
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
`TikTokExtractor.kt`. YouTube is handled by [yt-dlp](https://github.com/yt-dlp/yt-dlp), which the app updates by itself;
`tools/update-ytdlp.sh` refreshes the copy bundled with new installs.

## License

GPL-3.0, because the YouTube part uses the GPL-licensed
[youtubedl-android](https://github.com/yausername/youtubedl-android). See `LICENSE`.
