# Keep zxing core + nanohttpd classes; app has no reflection-heavy code.
-dontwarn java.awt.**

# NanoHTTPD: thread lifecycle + response pipeline rely on public API surface.
-keep class fi.iki.elonen.** { *; }

# ZXing core: QR generation for the donation address.
-keep class com.google.zxing.** { *; }

# Components launched by intent from outside the process.
-keep class dev.xferd.server.XferdService { *; }
-keep class dev.xferd.server.MainActivity { *; }

-dontwarn kotlin.**
-keepclassmembers class **$Companion { *; }
