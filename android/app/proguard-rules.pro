# JNA (used by the UniFFI bindings) works through reflection.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-dontwarn java.awt.**

# Generated bindings: structures and callbacks are looked up reflectively by JNA.
-keep class app.noctra.core.** { *; }
