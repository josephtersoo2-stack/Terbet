# TerBet Production R8 / ProGuard Keep Rules

# Preserve line numbers for crash diagnostics
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,*Annotation*

# Mozilla GeckoView & WebExtension JNI / Native Messaging Bridge
-keep class org.mozilla.geckoview.** { *; }
-keep class org.mozilla.gecko.** { *; }
-dontwarn org.mozilla.geckoview.**
-dontwarn org.mozilla.gecko.**

# SQLCipher Android JNI bindings
-keep class net.zetetic.** { *; }
-keep class net.sqlcipher.** { *; }
-dontwarn net.zetetic.**

# Kotlinx Serialization (Navigation routes, GeckoView Bridge events, Cloud DTOs, Autopilot models)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.terbet.**$$serializer { *; }
-keepclassmembers class com.terbet.** {
    *** Companion;
}
-keepclasseswithmembers class com.terbet.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.terbet.app.Route* { *; }

# Room entities, DAOs & generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# OkHttp / Coroutines / Security
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
