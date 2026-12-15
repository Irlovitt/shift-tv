# LibretroDroid: JNI callbacks and reflection-based lifecycle observers.
-keep class com.swordfish.libretrodroid.** { *; }
-keepclassmembers class * {
    @androidx.lifecycle.OnLifecycleEvent *;
}
