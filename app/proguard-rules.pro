# WebView JavaScript bridge
-keepclassmembers class app.glimpse.providers.WebViewBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# Error rows show the exception's class name, so keep those names readable after shrinking.
-keepnames class * extends java.lang.Throwable
