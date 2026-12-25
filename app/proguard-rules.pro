# Keep serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.mastermind.dashboard.**$$serializer { *; }
-keepclassmembers class com.mastermind.dashboard.** { *** Companion; }
-keepclasseswithmembers class com.mastermind.dashboard.** { kotlinx.serialization.KSerializer serializer(...); }

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# WorkManager workers instantiated by reflection
-keep class com.mastermind.dashboard.work.** extends androidx.work.ListenableWorker { <init>(...); }
