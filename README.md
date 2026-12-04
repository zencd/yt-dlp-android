# yt-dlp UI (Android)

A small, single-purpose Android app that downloads video URLs through
[yt-dlp](https://github.com/yt-dlp/yt-dlp), one job at a time, and saves the
finished file to the standard **Downloads/YTDLP** folder.

## Features

- Add any `http(s)` URL; jobs are queued and run one at a time.
- Live progress: percent, bytes, speed, ETA, current phase (video / audio /
  merging / saving).
- Pause and resume (partial `.part` data is kept), or stop and delete a job.
- Foreground service with `specialUse` type, partial wake lock and
  high-performance Wi-Fi lock, so downloads keep running with the screen off
  or after the app is swiped away from Recents.
- Progress notification with Pause / Stop actions and a completion
  notification.
- Everything is logged to a file (both app messages and full verbose yt-dlp
  output); share it from the top-bar menu.
- The actual yt-dlp / Python versions are shown on the first screen.
- **Settings → Upgrade yt-dlp** downloads the newest official release from
  PyPI and switches to it immediately, without reinstalling the APK.
- Files are published through MediaStore, so they appear immediately in the
  system Downloads app / file managers.

## Versioning

The app uses date-based versions such as `2026.01.30`, stored in
`app/version.properties`. The Android `versionCode` is derived from the same
date (`20260130`). The current app version is shown in the top-right menu →
**Settings**.

Set the version to today's date before a build:

```bash
./tools/set-version.sh
```

Or set an explicit date:

```bash
./tools/set-version.sh 2026.02.15
```

## Build

Requirements: JDK 17, Android SDK with platform 35, Python 3.13 available as
`python3.13` on `PATH` (Chaquopy's build Python), and NDK 26.1 only if you want
to rebuild ffmpeg.

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`local.properties` must point at your SDK (`sdk.dir=...`).

The APK is **arm64-v8a only** and targets Android 10+ (minSdk 29); it is built
for modern phones such as the OnePlus 13S.

## How it works

- **Chaquopy 17.2.0** embeds CPython 3.13 and runs `app/src/main/python/worker.py`
  in the app process. This is required because current yt-dlp needs Python 3.11+,
  while the commonly used `youtubedl-android` package still bundles Python 3.8.
- **yt-dlp** is pinned in `app/build.gradle.kts` and downloaded at build time.
- **ffmpeg and ffprobe** are minimal static builds of ffmpeg 9.1 placed in
  `app/src/main/jniLibs/arm64-v8a/libffmpeg.so` and `libffprobe.so`. They include
  demuxers, muxers, bitstream filters and common audio decoders (AAC, MP3, AC-3,
  E-AC-3, Opus, Vorbis, FLAC), but no video decoders, encoders or network
  support. The audio decoders let ffmpeg discover sample rate/channel count when
  remuxing MPEG-TS/HLS files; yt-dlp uses ffprobe to inspect metadata (for
  example when deciding whether an HLS download needs a fixup). Both are built
  as PIE executables with 16 KB page-size alignment, so Android 10+ will run
  them from the app's native library directory and the APK is compatible with
  16 KB-page devices (Android 15+). `tools/build-ffmpeg.sh` reproduces both
  builds.
- Downloads happen in the app-specific external work directory, then the file
  is copied into `Downloads/YTDLP` via MediaStore and the temporary copy is
  deleted.
- Jobs are persisted in SharedPreferences. A job that was active when the
  process died reappears as **Paused** with a Resume hint; partial data is kept.

## Updating yt-dlp

Open the top-right menu → **Settings** → **Upgrade yt-dlp**. The app asks PyPI
for the latest release, downloads the official wheel with Android's HTTP stack,
and unpacks it into the app's private `files/python-updates/current` directory.
That directory is put in front of the copy bundled in the APK on the next
Python start, so new downloads use the new version right away. The APK itself is
never modified.

If anything goes wrong, the previous version is restored. An installed update
that is no longer newer than the APK's bundled copy (for example after
installing a newer APK) is discarded automatically, and the installed version
and its origin are shown in Settings.

## Reliability on OnePlus / Oppo

Android may still freeze long background work on aggressive OEM builds. For
best results, use the **Battery settings** button in the app, and in
*App info → Battery* enable **Auto-launch** and **Allow background activity**.
Also allow notifications, since the foreground-service notification is what
keeps the process in the foreground.

## Logs

`/sdcard/Android/data/com.pasza.ytdlp/files/logs/ytdlp-android.log`

The file is rotated at 8 MB on the next app start. Use **Share log** in the
top-right menu to send it somewhere, or:

```bash
adb shell cat /sdcard/Android/data/com.pasza.ytdlp/files/logs/ytdlp-android.log
```
