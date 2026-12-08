# yt-dlp UI (Android)

A small, single-purpose Android app that downloads video URLs through
[yt-dlp](https://github.com/yt-dlp/yt-dlp), one job at a time, and saves the
finished file to the standard **Downloads/YTDLP** folder.

## Features

- Add one or more `http(s)` URLs from the app (separated by spaces or
  newlines); jobs are queued and run one at a time. Adding a URL that is
  already in the list is ignored with a short message.
- Before downloading, the app checks `Downloads/YTDLP` for the target file. If
  it is already there the job is marked completed and the file is not
  downloaded again.
- Live progress: percent, bytes, speed, ETA, current phase (video / audio /
  merging / saving).
- Pause and resume (partial `.part` data is kept), or stop and delete a job.
- Retries wait 30 seconds between attempts, so DNS/network outages are not
  burned through in one second. When the queue becomes empty, failed
  downloads get one automatic retry; manual Retry resets that allowance.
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
- **Settings → Download network** restricts video downloads to Wi-Fi only,
  cellular only, or any network (the default, preferring Wi-Fi). The choice
  applies to yt-dlp's sockets only; update checks, the web server and other
  app connections still use the system default network.
- Optional password-protected **web REST API** for listing, adding, starting,
  pausing and stopping downloads from another device on the same network.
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

### Release signing

Release builds are signed with the keystore configured in
`app/build.gradle.kts`. Credentials are read from `local.properties`
(gitignored) or `RELEASE_*` environment variables, so nothing secret is
committed. Add these properties to `local.properties`:

```properties
release.storeFile=/absolute/path/to/release.jks
release.storePassword=...
release.keyAlias=...
release.keyPassword=...
```

Or set `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and
`RELEASE_KEY_PASSWORD`.

**Back up the keystore and its password.** Losing them means you cannot publish
updates that install over an existing copy of the app. If you previously
installed a debug-signed build, uninstall it before installing a release-signed
APK; Android refuses to update across different signing keys.

If signing is not configured, Gradle produces
`app/build/outputs/apk/release/app-release-unsigned.apk`, and the publish script
refuses to upload it.

## Publishing a release

`tools/publish-release.sh` uploads the current release APK to GitHub Releases.
It reads the version from `app/version.properties`, never hardcodes it, and
does not commit, push, delete releases, or bump the version.

### Prerequisites

- The project is a Git repository with a GitHub `origin` remote and at least
  one pushed commit.
- Your GitHub account has write access to the repository. A public repository
  and a free GitHub account are sufficient.
- [GitHub CLI](https://cli.github.com/) (`gh`) is installed and authenticated.
- A signed release APK has been built.

Install `gh`:

```bash
# macOS
brew install gh

# Debian / Ubuntu
sudo apt install gh

# Fedora
sudo dnf install gh
```

Authenticate once (choose GitHub.com, HTTPS, and log in through the browser):

```bash
gh auth login
gh auth status
```

### Build the release APK

Set the version to today's date (or pass an explicit date), then build:

```bash
./tools/set-version.sh
./gradlew :app:assembleRelease
```

The script reads the APK from `app/build/outputs/apk/release/`, verifies that it
is signed, and prints the SHA-256 of the uploaded file.

### Publish

```bash
./tools/publish-release.sh
```

The script:

1. Checks `gh`, authentication, the repository, and write access.
2. Reads `versionName` from `app/version.properties` (for example
   `2026.12.04`) and uses the tag `v2026.12.04`.
3. Finds the release APK and copies it to
   `yt-dlp-android-v2026.12.04.apk` in a temporary directory.
4. Calculates and prints the SHA-256 checksum.
5. Refuses to continue if the tag or release already exists.
6. Creates the GitHub Release with automatically generated notes and uploads
   the APK.
7. Prints the release URL and a summary.

If a release already exists, bump the version and rebuild instead of trying to
overwrite it:

```bash
./tools/set-version.sh
./gradlew :app:assembleRelease
./tools/publish-release.sh
```

### Find and download the APK

Open the repository's **Releases** page, for example:

```text
https://github.com/OWNER/REPO/releases
```

The APK is listed under the `v<version>` release as
`yt-dlp-android-v<version>.apk`. You can also download it with `gh`:

```bash
gh release download v2026.12.04 --pattern '*.apk'
```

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
- The **Download network** setting picks the Wi-Fi or cellular network before a
  job starts and binds each yt-dlp socket to it with `Network.bindSocket()`.
  Only the Python worker's sockets are affected; the updater, the REST server
  and every other connection keep the system default network.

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

## Web REST API

The app can expose a small authenticated HTTP API so you can inspect and
control the download queue from a computer or another device on the same
network.

1. Set a password in the top-right menu → **Settings** → **Web server**.
   The app generates a random one on first use; **Generate** fills in a new
   one and **Save password** applies it. Requests use the password immediately,
   so no restart is needed.
2. Choose **Start web server** in the top-right menu. The menu item changes to
   **Stop web server**, a foreground notification appears, and Settings shows
   the URL, for example `http://192.168.1.50:8765`.
3. Stop it from the menu or from the notification action.

The server listens on all network interfaces on port `8765` and runs only while
started. It is plain HTTP, so only use it on a trusted LAN. Every request must
send the password either as `Authorization: Bearer <password>` or as HTTP Basic
with any username and the password (`curl -u ":<password>"`). Missing or wrong
credentials return `401`.

### Endpoints

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/health` | Returns `{"status":"ok"}`. |
| `GET` | `/api/downloads` | Returns a JSON array with every job and all metadata (id, url, title, status, phase, progress, bytes, speed, ETA, message, error, output file, timestamps). |
| `POST` | `/api/downloads` | Adds a download. Body: `{"url":"https://…"}`. Returns `201` and the new job, or `409` if the URL is already in the list. |
| `POST` | `/api/downloads/{id}/start` | Queues or resumes a job. Returns `200` with the updated job. |
| `POST` | `/api/downloads/{id}/pause` | Pauses an active or queued job. Returns `202` with the updated job. |
| `POST` | `/api/downloads/{id}/stop` | Stops an active job (asynchronously, status becomes `STOPPING`) or removes a job that is not running. Returns `202` for an active job, `204` otherwise. |

`404` means the job id is unknown; `409` means the action does not apply to the
job's current state (for example starting a completed job) or that the URL is
already in the download list.

For a USB connection instead of Wi-Fi, forward the port and use localhost:

```bash
adb forward tcp:8765 tcp:8765
export HOST=http://127.0.0.1:8765
```

### curl examples

```bash
export HOST=http://192.168.1.50:8765
export PASS='your-password-here'

# Health check
curl -s -H "Authorization: Bearer $PASS" "$HOST/api/health"

# List every download with all metadata
curl -s -H "Authorization: Bearer $PASS" "$HOST/api/downloads"

# Add a download and capture its id
JOB=$(curl -s -X POST \
  -H "Authorization: Bearer $PASS" \
  -H 'Content-Type: application/json' \
  -d '{"url":"https://www.youtube.com/watch?v=dQw4w9WgXcQ"}' \
  "$HOST/api/downloads" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
echo "$JOB"

# Pause it
curl -s -X POST -H "Authorization: Bearer $PASS" \
  "$HOST/api/downloads/$JOB/pause"

# Start (or resume) it
curl -s -X POST -H "Authorization: Bearer $PASS" \
  "$HOST/api/downloads/$JOB/start"

# Stop it
curl -s -X POST -H "Authorization: Bearer $PASS" \
  "$HOST/api/downloads/$JOB/stop"

# HTTP Basic also works; the username is ignored
curl -s -u ":$PASS" "$HOST/api/downloads"
```

### Browser UI

`tools/webui.py` is a small standalone browser UI and local proxy that uses
only the Python standard library. It serves a page on `127.0.0.1:8080` and
forwards `/api/*` requests to the REST API, adding the password server-side so
the browser never sees it:

```bash
export YTDLP_API_URL=http://192.168.1.50:8765
export YTDLP_API_PASSWORD='your-password-here'
python3 tools/webui.py
```

Then open <http://127.0.0.1:8080>. You can also pass `--api` and `--password`
explicitly; without a password the script prompts once on a terminal. For a USB
connection, run `adb forward tcp:8765 tcp:8765` and use the default API URL.
The UI binds to localhost by default; if you use `--host 0.0.0.0`, note that the
UI itself has no login.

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
