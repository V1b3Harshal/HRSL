# Advanced R8 Multi-Pass Bytecode Optimization & Anti-Decompiler Stripping
-optimizationpasses 5
-allowaccessmodification
-repackageclasses ''
-renamesourcefileattribute ''
-keepattributes !SourceFile,!LineNumberTable,!LocalVariableTable,!LocalVariableTypeTable,!MethodParameters
# Strip all Android Log.* invocations in release builds for blackbox operation
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
}

# Native JNI entrypoints (HrslNative)
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.v1b3.hrsl.core.native.HrslNative { *; }

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses, EnclosingMethod
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}
-dontwarn kotlinx.serialization.**

# OkHttp & Media3
-keep class okhttp3.** { *; }
-keepclassmembers class okhttp3.** { *; }
-keep class okio.** { *; }
-keepclassmembers class okio.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class androidx.media3.** { *; }

# Compose
-dontwarn androidx.compose.**

# CloudStream Plugin API boundary (keep all classes, members, static and synthetic bridge methods)
-keepattributes *Annotation*, InnerClasses, EnclosingMethod, Signature, MethodParameters
-keep class com.lagradost.cloudstream3.** { *; }
-keepclassmembers class com.lagradost.cloudstream3.** { *; }
-keepclassmembernames class com.lagradost.cloudstream3.** { *; }
-keep class com.lagradost.nicehttp.** { *; }
-keepclassmembers class com.lagradost.nicehttp.** { *; }
-keepclassmembernames class com.lagradost.nicehttp.** { *; }
-keep class com.lagradost.api.** { *; }
-keepclassmembers class com.lagradost.api.** { *; }
-keepclassmembernames class com.lagradost.api.** { *; }

# Kotlin stdlib & coroutines required by dynamic DEX plugins
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }

# AppCompat, Jsoup & Jackson required by dynamic DEX plugins
-keep class androidx.appcompat.** { *; }
-keep class org.jsoup.** { *; }
-keepclassmembers class org.jsoup.** { *; }
-dontwarn org.jspecify.**
-keep class com.fasterxml.jackson.** { *; }
-keepclassmembers class com.fasterxml.jackson.** { *; }

# Rhino & Jackson suppress rules
-dontwarn java.beans.**
-dontwarn org.mozilla.javascript.**
-keep class org.mozilla.javascript.** { *; }
-dontwarn com.fasterxml.jackson.**

# HRSL Core Models, Player & Pipeline
-keep class com.v1b3.hrsl.core.model.** { *; }
-keep class com.v1b3.hrsl.core.player.** { *; }
-keep class com.v1b3.hrsl.core.plugins.PluginLoader { *; }
-keep class com.v1b3.hrsl.core.pipeline.** { *; }

# Coil image loading
-dontwarn coil.**

# Ktor HTTP (required by FourKHDHub and CloudStream extractors)
-keep class io.ktor.** { *; }
-keepclassmembers class io.ktor.** { *; }
-keepclassmembernames class io.ktor.** { *; }
-dontwarn io.ktor.**
