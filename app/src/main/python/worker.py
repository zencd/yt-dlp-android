"""yt-dlp worker executed inside the app process through Chaquopy.

All download work happens on a single background thread owned by the Kotlin
DownloadEngine.  Progress is pushed back to Kotlin as small JSON strings, and
cancellation is cooperative: the progress hook checks a Java-side flag and
raises, leaving yt-dlp's .part file in place so a later Resume can continue.
"""

import importlib
import json
import logging
import os
import platform
import re
import shutil
import sys
import time
import zipfile

_LOG = None
_LOG_PATH = None
_ACTIVE_UPDATE = {"path": None}

MEDIA_EXTS = {
    ".mp4", ".mkv", ".webm", ".mov", ".avi", ".flv", ".ts", ".m4a",
    ".mp3", ".opus", ".ogg", ".oga", ".wav", ".aac", ".m4v", ".3gp",
}

# DNS failures and similar transient network errors can make yt-dlp retry
# very quickly.  Waiting between attempts gives the network time to recover
# instead of burning through all 20 retries in one second.
RETRY_DELAY_SECONDS = 30


def _retry_delay(n):
    return RETRY_DELAY_SECONDS


# The Settings screen lets the user restrict downloads to Wi-Fi or cellular.
# Kotlin selects the matching android.net.Network before a job starts; the
# helpers below make every Python socket use that network without touching
# sockets opened by the rest of the app (update checks, the REST server).
_NET_BINDING = {"installed": False, "binder": None}
_NET_ACTIVE = {"enabled": False}


def _install_network_binding():
    if _NET_BINDING["installed"]:
        return _NET_BINDING["binder"]
    _NET_BINDING["installed"] = True
    try:
        import socket as socket_module
        from java import jclass

        binder = jclass("com.pasza.ytdlp.download.DownloadNetworkBinder")
        parcel = jclass("android.os.ParcelFileDescriptor")
    except Exception:
        return None

    original_connect = socket_module.socket.connect
    original_connect_ex = socket_module.socket.connect_ex

    def bind(sock):
        if not _NET_ACTIVE["enabled"]:
            return
        try:
            fd = parcel.fromFd(sock.fileno())
        except Exception:
            return
        try:
            binder.bindSocket(fd.getFileDescriptor())
        finally:
            fd.close()

    def connect(self, address):
        bind(self)
        return original_connect(self, address)

    def connect_ex(self, address):
        bind(self)
        return original_connect_ex(self, address)

    socket_module.socket.connect = connect
    socket_module.socket.connect_ex = connect_ex
    _NET_BINDING["binder"] = binder
    return binder


def _begin_network_binding(log=None):
    """Enable socket binding for the current download, if Kotlin asked for it."""
    binder = _install_network_binding()
    try:
        enabled = binder is not None and bool(binder.hasBinding())
    except Exception:
        enabled = False
    _NET_ACTIVE["enabled"] = enabled
    if enabled and log is not None:
        log.info("Download sockets are bound to the selected network")
    return enabled


def _end_network_binding():
    _NET_ACTIVE["enabled"] = False


class Cancelled(Exception):
    pass


def _logger(log_path=None):
    global _LOG, _LOG_PATH
    if log_path:
        _LOG_PATH = log_path
    if _LOG is not None:
        return _LOG

    logger = logging.getLogger("ytdlp-android")
    logger.setLevel(logging.DEBUG)
    logger.propagate = False
    for handler in list(logger.handlers):
        logger.removeHandler(handler)

    if _LOG_PATH:
        os.makedirs(os.path.dirname(_LOG_PATH), exist_ok=True)
        fh = logging.FileHandler(_LOG_PATH, mode="a", encoding="utf-8")
        fh.setFormatter(logging.Formatter(
            "%(asctime)s [yt-dlp] %(levelname)s %(message)s",
            "%Y-%m-%d %H:%M:%S",
        ))
        logger.addHandler(fh)

    # Also mirror to stdout, which Chaquopy redirects to logcat (python.stdout).
    sh = logging.StreamHandler(sys.stdout)
    sh.setFormatter(logging.Formatter("[yt-dlp] %(levelname)s %(message)s"))
    logger.addHandler(sh)

    _LOG = logger
    return _LOG


class _BridgeLogger:
    """yt-dlp logger adapter: every engine message lands in the app log."""

    def __init__(self, logger):
        self.log = logger

    def debug(self, msg):
        if msg.startswith("[debug] "):
            self.log.debug(msg)
        else:
            self.log.info(msg)

    def info(self, msg):
        self.log.info(msg)

    def warning(self, msg):
        self.log.warning(msg)

    def error(self, msg):
        self.log.error(msg)


def version_info():
    """Return the exactly loaded yt-dlp + Python versions as JSON."""
    import yt_dlp

    info = {
        "ytdlp": getattr(yt_dlp.version, "__version__", "unknown"),
        "python": platform.python_version(),
        "implementation": platform.python_implementation(),
        "executable": sys.executable or "",
    }
    try:
        from yt_dlp.version import __variant__  # type: ignore
        if __variant__:
            info["variant"] = __variant__
    except Exception:
        pass
    try:
        active = _ACTIVE_UPDATE["path"]
        module_file = os.path.abspath(getattr(yt_dlp, "__file__", "") or "")
        info["source"] = (
            "updated"
            if active and module_file.startswith(os.path.abspath(active) + os.sep)
            else "bundled"
        )
    except Exception:
        info["source"] = "bundled"
    return json.dumps(info)


def _update_dir_path(update_dir):
    return os.path.join(update_dir, "current")


def _version_tuple(value):
    parts = re.findall(r"\d+", value or "")
    return tuple(int(part) for part in parts[:4])


def _read_version(path):
    try:
        with open(os.path.join(path, "yt_dlp", "version.py"), encoding="utf-8") as handle:
            match = re.search(r"__version__\s*=\s*['\"]([^'\"]+)", handle.read())
        return match.group(1) if match else None
    except Exception:
        return None


def activate_updates(update_dir):
    """Put a runtime-downloaded yt-dlp copy in front of the bundled one.

    Safe to call repeatedly and never raises: a broken update simply falls
    back to the version shipped inside the APK. An update that is no longer
    newer than the bundled copy (for example after installing a newer APK) is
    discarded so it cannot shadow it forever.
    """
    try:
        path = os.path.abspath(_update_dir_path(update_dir))
        if _ACTIVE_UPDATE["path"] == path:
            return True
        update_version = _read_version(path)
        if not update_version:
            # Incomplete or malformed install; never let it shadow the APK copy.
            shutil.rmtree(path, ignore_errors=True)
            return False

        try:
            import yt_dlp
            bundled_version = getattr(yt_dlp.version, "__version__", None)
        except Exception:
            bundled_version = None

        if bundled_version and _version_tuple(update_version) <= _version_tuple(bundled_version):
            shutil.rmtree(path, ignore_errors=True)
            return False

        if path in sys.path:
            sys.path.remove(path)
        sys.path.insert(0, path)
        importlib.invalidate_caches()
        _ACTIVE_UPDATE["path"] = path
        # The comparison above imported the bundled copy; drop it so the next
        # import actually comes from the update directory.
        _purge_ytdlp()
        return True
    except Exception:
        return False


def _purge_ytdlp():
    for name in list(sys.modules):
        if name == "yt_dlp" or name.startswith("yt_dlp."):
            sys.modules.pop(name, None)
    importlib.invalidate_caches()


def install_ytdlp_wheel(update_dir, wheel_path, log_path):
    """Install an already-downloaded yt-dlp wheel and activate it.

    The update stays inside the app's private files directory; the APK copy is
    never modified. On any failure the previous version is restored.

    Returns JSON:
      {"status": "updated", "from": "...", "to": "...", "source": "updated"}
      {"status": "error", "error": "..."}
    """
    log = _logger(log_path)
    staging = os.path.join(update_dir, "staging")
    current = _update_dir_path(update_dir)
    backup = os.path.join(update_dir, "current.backup")

    try:
        activate_updates(update_dir)
        import yt_dlp
        current_version = getattr(yt_dlp.version, "__version__", "unknown")

        os.makedirs(update_dir, exist_ok=True)
        shutil.rmtree(staging, ignore_errors=True)
        with zipfile.ZipFile(wheel_path) as archive:
            for name in archive.namelist():
                if name.startswith("/") or ".." in name.split("/"):
                    raise RuntimeError("Refusing unsafe path in the yt-dlp wheel")
            archive.extractall(staging)
        if not os.path.isfile(os.path.join(staging, "yt_dlp", "version.py")):
            raise RuntimeError("The downloaded wheel does not contain yt_dlp/version.py")

        shutil.rmtree(backup, ignore_errors=True)
        had_previous = os.path.isdir(current)
        if had_previous:
            os.replace(current, backup)
        try:
            os.replace(staging, current)
            _purge_ytdlp()
            _ACTIVE_UPDATE["path"] = None
            activate_updates(update_dir)
            import yt_dlp as updated_ytdlp
            new_version = getattr(updated_ytdlp.version, "__version__", "unknown")
            log.info("yt-dlp updated: %s -> %s", current_version, new_version)
        except Exception:
            shutil.rmtree(current, ignore_errors=True)
            if had_previous and os.path.isdir(backup):
                os.replace(backup, current)
            _purge_ytdlp()
            _ACTIVE_UPDATE["path"] = None
            activate_updates(update_dir)
            try:
                import yt_dlp  # noqa: F401
            except Exception:
                pass
            raise

        shutil.rmtree(backup, ignore_errors=True)
        shutil.rmtree(staging, ignore_errors=True)
        try:
            os.remove(wheel_path)
        except OSError:
            pass
        return json.dumps({
            "status": "updated",
            "from": current_version,
            "to": new_version,
            "source": "updated",
            "python": platform.python_version(),
        })
    except Exception as exc:
        log.exception("yt-dlp update failed")
        shutil.rmtree(staging, ignore_errors=True)
        try:
            os.remove(wheel_path)
        except OSError:
            pass
        return json.dumps({"status": "error", "error": str(exc)})


def _human_bytes(n):
    try:
        n = float(n)
    except (TypeError, ValueError):
        return "?"
    for unit in ("B", "KiB", "MiB", "GiB"):
        if n < 1024.0 or unit == "GiB":
            return f"{n:.3f}{unit}" if unit != "B" else f"{int(n)}B"
        n /= 1024.0
    return "?"


def _pick_output(dest_dir):
    """Pick the largest finished media file in the per-job directory."""
    best = None
    best_size = -1
    try:
        for entry in os.scandir(dest_dir):
            if not entry.is_file():
                continue
            name = entry.name
            lower = name.lower()
            if lower.endswith((".part", ".ytdl", ".temp", ".jpg", ".jpeg", ".png", ".webp", ".json")):
                continue
            ext = os.path.splitext(lower)[1]
            if ext not in MEDIA_EXTS:
                continue
            size = entry.stat().st_size
            if size > best_size:
                best, best_size = entry.path, size
    except OSError:
        pass
    return best


def download(url, dest_dir, log_path, ffmpeg_path, control, progress, existing=None):
    """Download one URL into dest_dir.

    ``existing`` is an optional Java object with a ``lookup(filename)`` method
    that returns JSON for a matching file in the public Downloads folder (or
    None).  When a match is found the download is skipped and the caller marks
    the job as completed.

    Returns a JSON string:
      {"status": "completed", "filepath": "...", "title": "...", "size": n}
      {"status": "exists", "outputName": "...", "outputPath": "...",
       "outputUri": "...", "title": "...", "size": n}
      {"status": "cancelled"}
      {"status": "error", "error": "..."}
    """
    log = _logger(log_path)
    log.info("=" * 70)
    log.info("Starting job")
    log.info("URL: %s", url)
    log.info("Output directory: %s", dest_dir)
    log.info("ffmpeg: %s", ffmpeg_path)
    os.makedirs(dest_dir, exist_ok=True)

    import yt_dlp

    log.info("yt-dlp version: %s", getattr(yt_dlp.version, "__version__", "unknown"))
    log.info("Python: %s", platform.python_version())

    captured_title = {"value": None}
    last_log = {"t": 0.0, "pct": -1}
    completed_streams = {"n": 0}
    agg = {"completed": 0, "total": 0, "last_emit": 0.0, "last_phase": ""}

    def emit(payload):
        try:
            progress.onProgress(json.dumps(payload))
        except Exception:
            log.exception("Failed to deliver progress to Kotlin")

    def size_of(fmt):
        return int(fmt.get("filesize") or fmt.get("filesize_approx") or 0)

    def remember_total(info):
        """Sum the sizes of every stream selected for this download.

        yt-dlp's progress hook only reports the total of the stream currently in
        flight, so without this a video+audio merge would restart at 0% halfway
        through.  The metadata pass gives us both stream sizes up front.
        """
        formats = info.get("requested_formats") or []
        sizes = [size_of(f) for f in formats]
        if formats and all(sizes):
            agg["total"] = sum(sizes)
        else:
            agg["total"] = size_of(info)
        return agg["total"]

    def expected_total(info):
        if agg["total"] > 0:
            return agg["total"]
        return remember_total(info)

    def check_cancel():
        try:
            if control.isCancelled():
                raise Cancelled("cancelled by user")
        except Cancelled:
            raise
        except Exception:
            # If the bridge is gone we keep downloading; the service controls life.
            pass

    def progress_hook(d):
        check_cancel()
        status = d.get("status")
        info = d.get("info_dict") or {}
        title = info.get("title") or captured_title["value"]
        if title and title != captured_title["value"]:
            captured_title["value"] = title

        if status == "downloading":
            stream_total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
            stream_done = d.get("downloaded_bytes") or 0
            speed = float(d.get("speed") or 0)
            grand_total = expected_total(info)
            if grand_total > 0:
                done = agg["completed"] + stream_done
                total = grand_total
                pct = done / total * 100.0
                # Overall ETA across every stream, since yt-dlp only reports the
                # ETA of the stream currently in flight.
                eta = int(max(0.0, (total - done) / speed)) if speed > 0 else None
            else:
                done = stream_done
                total = stream_total
                pct = (stream_done / stream_total * 100.0) if stream_total else 0.0
                eta = d.get("eta")
            pct = max(0.0, min(100.0, pct))
            codec = (info.get("vcodec") or "").lower()
            acodec = (info.get("acodec") or "").lower()
            if codec and codec != "none" and acodec and acodec != "none":
                phase = "Downloading"
            elif codec and codec != "none":
                phase = "Downloading video"
            elif acodec and acodec != "none":
                phase = "Downloading audio"
            else:
                phase = "Downloading"

            frag = d.get("fragment_index")
            frags = d.get("fragment_count")
            emit({
                "status": "downloading",
                "phase": phase,
                "title": title or "",
                "downloaded": int(done),
                "total": int(total),
                "speed": speed,
                "eta": int(eta) if eta is not None else None,
                "fragment": int(frag) if frag is not None else None,
                "fragments": int(frags) if frags is not None else None,
                "percent": round(pct, 2),
            })

            now = time.monotonic()
            if now - last_log["t"] >= 5.0:
                last_log["t"] = now
                log.info(
                    "%s: %.3f%% (%s / %s) at %s/s ETA %ss",
                    phase, pct, _human_bytes(done),
                    _human_bytes(total) if total else "?",
                    _human_bytes(speed), eta if eta is not None else "?",
                )

        elif status == "finished":
            stream_total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
            stream_done = d.get("downloaded_bytes") or 0
            agg["completed"] += int(max(stream_done, stream_total))
            completed_streams["n"] += 1
            pct = (agg["completed"] / agg["total"] * 100.0) if agg["total"] else 100.0
            emit({
                "status": "finished",
                "phase": "Processing",
                "title": title or "",
                "percent": round(max(0.0, min(100.0, pct)), 2),
                "streams": completed_streams["n"],
            })
            log.info("Stream finished: %s", d.get("filename") or "(unknown)")
        elif status == "error":
            emit({"status": "error", "phase": "Error", "title": title or ""})

    def postprocessor_hook(d):
        check_cancel()
        info = d.get("info_dict") or {}
        title = info.get("title") or captured_title["value"]
        if title:
            captured_title["value"] = title
        pp = d.get("postprocessor") or ""
        status = d.get("status") or ""
        phase = "Processing"
        if "Merger" in pp:
            phase = "Merging audio + video"
        elif "Fixup" in pp or "VideoRemuxer" in pp:
            phase = "Remuxing"
        elif "MoveFiles" in pp:
            phase = "Finalizing"
        emit({
            "status": "postprocessing",
            "phase": phase,
            "title": title or "",
            "postprocessor": pp,
            "pp_status": status,
        })
        log.info("Postprocessor %s: %s", pp, status)

    opts = {
        # Prefer H.264 MP4 + M4A (best Android/Downloads compatibility), then
        # any MP4, then whatever the extractor considers best.
        "format": (
            "bv*[ext=mp4][vcodec^=avc1]+ba[ext=m4a]"
            "/bv*[ext=mp4]+ba[ext=m4a]"
            "/b[ext=mp4]"
            "/bv*+ba/b"
        ),
        "outtmpl": os.path.join(dest_dir, "%(title).140B [%(id)s].%(ext)s"),
        "paths": {"home": dest_dir, "temp": dest_dir},
        "noplaylist": True,
        "continuedl": True,
        "overwrites": False,
        "nopart": False,
        "retries": 20,
        "fragment_retries": 20,
        "extractor_retries": 5,
        "file_access_retries": 5,
        "retry_sleep_functions": {
            "http": _retry_delay,
            "fragment": _retry_delay,
            "extractor": _retry_delay,
            "file_access": _retry_delay,
        },
        "socket_timeout": 30,
        "concurrent_fragment_downloads": 4,
        "progress_hooks": [progress_hook],
        "postprocessor_hooks": [postprocessor_hook],
        "logger": _BridgeLogger(log),
        "ffmpeg_location": ffmpeg_path,
        "cachedir": os.path.join(dest_dir, ".cache"),
        "quiet": False,
        "verbose": True,
        "noprogress": True,
        "no_color": True,
        "writethumbnail": False,
        "writesubtitles": False,
        "writeautomaticsub": False,
        "windowsfilenames": False,
        "restrictfilenames": False,
        "trim_file_name": 0,
    }

    _begin_network_binding(log)
    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            # Pass 1: metadata only.  This gives us the title and the sizes of
            # every stream up front, so progress covers video+audio as one unit.
            pre = ydl.extract_info(url, download=False)
            title = (pre or {}).get("title")
            if title:
                captured_title["value"] = title
            total = remember_total(pre or {})
            log.info("Title: %s", title or "(unknown)")
            log.info("Expected size: %s", _human_bytes(total) if total else "?")
            emit({
                "status": "preparing",
                "phase": "Fetching video info",
                "title": title or "",
                "total": int(total),
                "percent": 0.0,
            })

            # If the target file is already in the public Downloads folder we
            # do not download it again; the Kotlin side will mark this job as
            # completed and reuse the existing file.
            if existing is not None:
                try:
                    expected_name = os.path.basename(ydl.prepare_filename(pre) or "")
                    if expected_name:
                        found = existing.lookup(expected_name)
                        if found:
                            data = json.loads(found)
                            data["status"] = "exists"
                            data["title"] = title or ""
                            log.info(
                                "Skipping download; file already exists: %s",
                                expected_name,
                            )
                            return json.dumps(data)
                except Exception:
                    log.exception("Could not check for an existing target file")

            # Pass 2: reuse the processed metadata and actually download.
            info = ydl.process_ie_result(pre, download=True)
        title = (info or {}).get("title") or captured_title["value"] or "video"
        path = _pick_output(dest_dir)
        if not path:
            log.error("Download finished but no output file was found in %s", dest_dir)
            return json.dumps({"status": "error", "error": "No output file was produced"})
        size = os.path.getsize(path)
        log.info("Completed: %s (%s)", path, _human_bytes(size))
        return json.dumps({
            "status": "completed",
            "filepath": path,
            "title": title,
            "size": size,
        })
    except Cancelled:
        log.info("Job cancelled (pause/stop)")
        return json.dumps({"status": "cancelled"})
    except Exception as exc:
        if _is_cancelled(control):
            log.info("Job aborted because it was cancelled: %s", exc)
            return json.dumps({"status": "cancelled"})
        log.exception("Download failed")
        return json.dumps({"status": "error", "error": str(exc)})
    finally:
        _end_network_binding()
        try:
            progress.onProgress(json.dumps({"status": "idle"}))
        except Exception:
            pass


def _is_cancelled(control):
    try:
        return bool(control.isCancelled())
    except Exception:
        return False


def _cleanup_dir(path):
    import shutil
    try:
        shutil.rmtree(path, ignore_errors=True)
    except Exception:
        pass


def delete_job_dir(path):
    _cleanup_dir(path)
    return json.dumps({"ok": True})
