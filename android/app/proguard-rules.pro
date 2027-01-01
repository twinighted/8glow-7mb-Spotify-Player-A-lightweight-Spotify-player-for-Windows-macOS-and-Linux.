# The Discord Social SDK wrapper, its JNI entry points and the bundled WebRTC
# helper classes are loaded by name. Rules follow the SDK's own proguard.txt.
-keep class org.webrtc.** { *; }
-keep class com.discord.** { *; }
