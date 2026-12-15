# LibretroDroid: JNI callbacks and reflection-based lifecycle observers.
-keep class com.swordfish.libretrodroid.** { *; }
-keepclassmembers class * {
    @androidx.lifecycle.OnLifecycleEvent *;
}

# dadb (ADB client for one-press setup) and okio.
-keep class dadb.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
