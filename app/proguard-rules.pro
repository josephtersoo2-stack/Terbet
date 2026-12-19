# TerBet Production R8 / ProGuard Keep Rules

# Preserve line numbers and annotations for crash diagnostics & serialization
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,*Annotation*

# Mozilla GeckoView & WebExtension JNI / Native Messaging Bridge
-keep class org.mozilla.geckoview.** { *; }
-keep class org.mozilla.gecko.** { *; }
-keep class mozilla.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
-dontwarn org.mozilla.geckoview.**
-dontwarn org.mozilla.gecko.**
-dontwarn mozilla.**

# SQLCipher Android JNI bindings
-keep class net.zetetic.** { *; }
-keep class net.sqlcipher.** { *; }
-dontwarn net.zetetic.**
-dontwarn net.sqlcipher.**

# Kotlinx Serialization (Navigation routes, GeckoView Bridge events, Cloud DTOs, Autopilot models)
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.terbet.**$$serializer { *; }
-keep @kotlinx.serialization.Serializable class com.terbet.** { *; }
-keepclassmembers class com.terbet.** {
    *** Companion;
}
-keepclasseswithmembers class com.terbet.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers enum com.terbet.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep class com.terbet.app.Route* { *; }

# Room entities, DAOs & generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# WorkManager workers instantiated via reflection
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# AndroidX Biometric & Core SplashScreen
-keep class androidx.biometric.** { *; }
-keep class androidx.core.splashscreen.** { *; }
-dontwarn androidx.biometric.**

# Ably Realtime SDK (uses Gson, MsgPack, and reflection internally)
-keep class io.ably.** { *; }
-keep class com.google.gson.** { *; }
-keep class org.msgpack.** { *; }
-dontwarn io.ably.**
-dontwarn org.msgpack.**
-dontwarn fi.iki.elonen.**
-dontwarn com.google.gson.**

# OkHttp / Okio / Coroutines / Conscrypt
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn java.lang.invoke.**
-dontwarn java.beans.**
-dontwarn org.yaml.snakeyaml.**
