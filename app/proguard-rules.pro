# --- Encore release (R8) rules ---
# Better crash logs: keep line numbers, hide source file names.
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*
-renamesourcefileattribute SourceFile

# NewPipeExtractor parses YouTube with reflection-heavy code and runs YouTube's player JS in Rhino.
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-keep class com.grack.nanojson.** { *; }
-keep class org.jsoup.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-dontwarn org.jsoup.**
-dontwarn com.google.re2j.**
-dontwarn org.slf4j.**

# PoToken WebView bridge methods are called from JavaScript.
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }

# Our own models are read reflectively in a few places (JSON cache, field access); keep them whole.
-keep class dev.abhi.riff.** { *; }

# OkHttp / Okio optional platform classes.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
