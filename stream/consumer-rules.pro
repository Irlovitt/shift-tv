# Native code calls back into these classes by name.
-keep class com.limelight.nvstream.jni.** { *; }
-keep class com.limelight.nvstream.** { *; }
-keep class com.limelight.binding.** { *; }
-dontwarn org.jcodec.**
-dontwarn javax.jmdns.**
