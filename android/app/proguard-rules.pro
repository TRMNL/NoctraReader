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
