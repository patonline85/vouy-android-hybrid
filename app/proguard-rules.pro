# Giữ nguyên cầu nối @JavascriptInterface
-keepclassmembers class vn.io.vouy.app.webview.VouyAndroidBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
-keepattributes *Annotation*

# Giữ nguyên Media3, Firebase Messaging & Android Credential Manager (Google Sign-In Native)
-keep class androidx.media3.** { *; }
-keep class vn.io.vouy.app.media.** { *; }
-keep class vn.io.vouy.app.notifications.** { *; }
-keep class vn.io.vouy.app.download.** { *; }
-keep class vn.io.vouy.app.auth.** { *; }
-keep class vn.io.vouy.app.update.** { *; }
-keep class vn.io.vouy.app.location.** { *; }
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-dontwarn com.google.android.play.core.**
