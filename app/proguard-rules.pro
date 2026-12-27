# Add project specific ProGuard rules here.
# Keep Sara services and reflection/serialization targets safe for release builds.

-keep class com.example.service.** { *; }
-keep class com.example.data.db.** { *; }
-keep class androidx.room.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes *Annotation*
-keepattributes SourceFile,LineNumberTable
