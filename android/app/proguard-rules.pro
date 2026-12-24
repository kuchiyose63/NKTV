-keep class io.flutter.** { *; }
-dontwarn io.flutter.embedding.**
-keep class com.mastiwul.nadaktv.** { *; }

# youtubedl-android & FFmpeg
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.ffmpeg.** { *; }
-dontwarn com.yausername.**

# Dependency internal youtubedl-android
-keep class org.apache.commons.io.** { *; }
-keep class org.apache.commons.compress.** { *; }
-dontwarn org.apache.commons.**
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**
-keep class com.google.gson.** { *; }
-dontwarn com.google.gson.**
-keep class kotlin.** { *; }
-dontwarn kotlin.**
