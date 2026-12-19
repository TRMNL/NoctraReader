# JNA (used by the UniFFI bindings) works through reflection.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-dontwarn java.awt.**

# Generated bindings: structures and callbacks are looked up reflectively by JNA.
-keep class app.noctra.core.** { *; }

# Crash logs on GitHub should be readable without a mapping file: keep class and method
# names, file names and line numbers. Unused code is still removed and optimized.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Mihon extensions are loaded at run time and call these libraries and the extension API
# (eu.kanade.tachiyomi) by name, so they must stay whole. Same list as Mihon's.
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod
-keep class eu.kanade.tachiyomi.** { *; }
-keep,allowshrinking class * extends uy.kohesive.injekt.api.FullTypeReference
-keep,allowoptimization class androidx.preference.** { public protected *; }
-keep,allowoptimization class kotlin.** { public protected *; }
-keep,allowoptimization class kotlinx.coroutines.** { public protected *; }
-keep,allowoptimization class kotlinx.serialization.** { public protected *; }
-keep,allowoptimization class okhttp3.** { public protected *; }
-keep,allowoptimization class okio.** { public protected *; }
-keep,allowoptimization class org.jsoup.** { public protected *; }
-keep,allowoptimization class app.cash.quickjs.** { public protected *; }
-keep,allowoptimization class uy.kohesive.injekt.** { public protected *; }
-keep,allowoptimization class com.squareup.zstd.** { public protected *; }
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.jspecify.**
-dontwarn javax.annotation.**
