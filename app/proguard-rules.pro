# exwa release build rules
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
