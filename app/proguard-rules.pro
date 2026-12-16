# ProGuard rules for NeoBrowser
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes Signature,InnerClasses,EnclosingMethod
-keep class com.neo.browser.extensions.** { *; }
-keep class com.neo.browser.download.** { *; }
-keep class com.neo.browser.data.** { *; }
