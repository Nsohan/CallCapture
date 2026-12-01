# ProGuard rules for CallCapture
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# App entrypoints & services
-keep class com.nhs.callcapture.** { *; }

# libadb-android & native JNI
-keep class io.github.muntashirakon.adb.** { *; }
-dontwarn io.github.muntashirakon.adb.**

# Conscrypt TLS provider
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**

# BouncyCastle
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-dontwarn org.bouncycastle.**

# Shizuku
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
