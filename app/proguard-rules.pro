# Keep Chaquopy and Python bridge classes; Chaquopy reflects into them.
-keep class com.chaquo.python.** { *; }
-keep class com.pasza.ytdlp.download.PyControl { *; }
-keep class com.pasza.ytdlp.download.PyProgress { *; }

# org.json is part of the platform, nothing to keep.
