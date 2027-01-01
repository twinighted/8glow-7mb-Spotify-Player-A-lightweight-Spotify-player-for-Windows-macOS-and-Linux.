# The Discord Social SDK wrapper and its JNI entry points are loaded by name.
# Only these classes are referenced (the WebRTC voice classes are not used; the
# tiny com.discord.org.webrtc.ContextUtils stub is covered by the first rule).
-keep class com.discord.** { *; }
