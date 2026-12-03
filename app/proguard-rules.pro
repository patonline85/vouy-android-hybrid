# Giữ nguyên cầu nối @JavascriptInterface
-keepclassmembers class vn.io.vouy.app.webview.VouyAndroidBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
-keepattributes *Annotation*

# Giữ nguyên Media3 & Firebase Messaging
-keep class androidx.media3.** { *; }
-keep class vn.io.vouy.app.media.** { *; }
-keep class vn.io.vouy.app.notifications.** { *; }
-keep class vn.io.vouy.app.download.** { *; }
