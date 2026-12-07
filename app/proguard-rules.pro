# The web interface calls these methods by name through window.Android.
-keepclassmembers class com.nightwise.app.Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
# Components named in the manifest are kept by AAPT; keep the widget provider's class name stable too.
-keep class com.nightwise.app.NightwiseWidget
-dontwarn javax.annotation.**
-dontwarn org.jetbrains.annotations.**
-dontwarn kotlinx.coroutines.debug.**
-dontwarn java.lang.invoke.StringConcatFactory
