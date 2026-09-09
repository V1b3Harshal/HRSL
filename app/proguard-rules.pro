-dontoptimize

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
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class androidx.media3.** { *; }

# Compose
-dontwarn androidx.compose.**

# CloudStream Plugin API boundary (keep all members and synthetic constructors)
-keep class com.lagradost.cloudstream3.** { *; }
-keep class com.lagradost.nicehttp.** { *; }
-keep class com.lagradost.api.** { *; }
-keepclassmembers class com.lagradost.nicehttp.** { <init>(...); }
-keepclassmembers class com.lagradost.cloudstream3.** { <init>(...); }

# Kotlin stdlib & coroutines required by dynamic DEX plugins
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }

# AppCompat & Jackson required by dynamic DEX plugins
-keep class androidx.appcompat.** { *; }
-keep class com.fasterxml.jackson.** { *; }

# Rhino & Jackson suppress rules
-dontwarn java.beans.**
-dontwarn org.mozilla.javascript.**
-keep class org.mozilla.javascript.** { *; }
-dontwarn com.fasterxml.jackson.**
