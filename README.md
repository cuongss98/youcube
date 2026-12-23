# YouCube for Android

A native, ad-free YouTube client for Android 8.0+ (API 26+), built with **Kotlin**, **Jetpack Compose (Material 3 + Material You)**, **Media3 (ExoPlayer)**, **Room**, and **NewPipeExtractor**. The source is in `Android/StreamTube-Android/` (version `1.2.3`).

Signed APKs are on the [Releases page](https://github.com/cuongss98/youcube/releases).

<p align="center">
  <img src="docs/screenshots/android.png" alt="YouCube Android — Watch Player" width="260" />
  <img src="docs/screenshots/android-comments.png" alt="YouCube Android — Comments" width="260" />
  <img src="docs/screenshots/android-channel.png" alt="YouCube Android — Channel & Mini-Player" width="260" />
</p>

**Android features**
- **A Home that follows you**: built from what you watch and search for (in the app and, when signed in, on your Google account), mixed with your account's own recommendations and new uploads from your subscriptions. Pull to refresh for a fresh pick, and it keeps loading as you scroll
- **Live chat**: read a stream's Top chat or every message as it arrives, and chat when signed in
- **A player like YouTube's**: autoplay switch and captions button at the top, end screen cards, an "Up next" countdown, like / dislike / comments / save / share under the fullscreen seek bar, chapters and comments beside the video, and swipe up in fullscreen for more videos
- **Account sync**: signing in brings in your subscriptions, watch history and search history; pull down on the **You** tab to sync again
- **Navigation like YouTube's**: tap the current tab to jump to the top (again to refresh), tap it from a sub-page to go back to its main page; swipe the comments, description, chapters and queue panels down to close them
- **Ad-free playback**: DASH/HLS/progressive streams up to 4K, codec selection (AV1, VP9, H.264), audio-only mode, playback speed (with per-channel memory), chapters, seek-bar preview thumbnails, customizable captions, and `FLAG_KEEP_SCREEN_ON` during video, mini-player, and PiP playback
- **Smooth mini-player, PiP & background controls**: draggable YouTube-style mini-player, Picture-in-Picture with source-rect transitions, lock-screen / system-tray `MediaSessionService` controls, and automatic video-track suspension in the background to save battery
- **Gestures**: double-tap to seek, press-and-hold for 2x speed, swipe for brightness/volume, and swipe down to exit fullscreen
- **Shorts**: dedicated vertical Shorts player with interactive seekbar, hold-for-2x speed, half-to-full comments sheet, clickable channel navigation, and auto-advance
- **Comments**: sort by **Top**, **Timed**, or **Newest**, expandable reply threads, and a **Reply** option in the comment menu
- **SponsorBlock, Return YouTube Dislike & DeArrow**: full per-category SponsorBlock skipping, RYD dislike counts, and DeArrow community titles/thumbnails
- **Offline downloads**: background downloads via WorkManager (MP4 or M4A audio) to app storage or `Download/YouCube`
- **Your data stays local**: Room SQLite database for subscriptions, watch history, search history, and playlists; import/export via Google Takeout CSV, NewPipe JSON, FreeTube, OPML, or full JSON backup
- **Privacy & security**: HTTPS-only (`usesCleartextTraffic="false"` with system CA trust only), optional IPv4-only / HTTP / SOCKS5 proxy, and Android Keystore-backed token storage

## Building

You need JDK 17 or newer (CI uses 21) and the Android SDK with platform 36 and build-tools 36.0.0. Set `ANDROID_HOME`, or put `sdk.dir` in `Android/StreamTube-Android/local.properties`. Then, on Windows:

```powershell
cd Android\StreamTube-Android
.\gradlew.bat assembleDebug
```

On Linux or macOS, use `./gradlew assembleDebug`. The APK ends up in `app/build/outputs/apk/debug/`.

Release builds are signed with the keystore described in `keystore/keystore.properties`, or with the `ANDROID_KEYSTORE_PATH`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD` environment variables.

## Credits

[NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor), [SponsorBlock](https://sponsor.ajay.app), [DeArrow](https://dearrow.ajay.app) and [Return YouTube Dislike](https://returnyoutubedislike.com).

It's an independent project and isn't affiliated with or endorsed by YouTube or Google.

## License

[MIT](LICENSE)
