-keep class com.dualplane.kdp.data.** { *; }
-keep class com.dualplane.kdp.sync.** { *; }
-keep class com.dualplane.kdp.widget.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
