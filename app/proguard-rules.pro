# exwa release build rules
# WebRTC loads JNI Zero by name during JNI_OnLoad, before Kotlin can catch errors.
-keep class org.jni_zero.JniZero { private static *** init(); private static void crashIfMultiplexingMisaligned(long,long); }
-keep class org.jni_zero.CommonApis { *; }
-keep class org.webrtc.** { *; }
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keep class app.orubus.exwa.data.ExwaCore { *; }
-keepclassmembers class app.orubus.exwa.data.ExwaCore { *; }
-keep class app.orubus.exwa.ota.** { *; }
-keep class app.orubus.exwa.engine.** { *; }
-dontwarn org.slf4j.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# keep native lib entry points
-keepclasseswithmembernames class * { native <methods>; }

# security-crypto pulls Tink, whose optional compile-only annotations are
# not on the runtime classpath — harmless, tell R8 to skip the warnings
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.api.client.**
-dontwarn org.joda.time.**

# The speech JNI bridge includes unused desktop JNA window helpers.
# Only those optional AWT types are absent from Android.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
