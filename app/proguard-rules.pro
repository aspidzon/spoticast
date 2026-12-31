# Keep Kotlinx Serialization models & generated serializers
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keep class dev.spoticast.app.ws.** { *; }
-keep class dev.spoticast.app.scheduler.** { *; }
-keep class dev.spoticast.app.updater.GitHubRelease { *; }
-keep class dev.spoticast.app.updater.GitHubRelease$** { *; }
-keep class dev.spoticast.app.updater.ReleaseAsset { *; }
-keep class dev.spoticast.app.updater.ReleaseAsset$** { *; }

# Keep Tink / EncryptedSharedPreferences protobuf messages & key managers
-keep class com.google.crypto.tink.shaded.protobuf.** { *; }
-keep class androidx.core.content.FileProvider { *; }

# Silence missing optional codec/JVM-only class warnings in commons-compress, OkHttp & Tink
-dontwarn org.apache.commons.compress.**
-dontwarn org.apache.commons.io.**
-dontwarn org.apache.commons.codec.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.**
-dontwarn org.osgi.**
-dontwarn javax.annotation.**
-dontwarn javax.naming.**
-dontwarn java.lang.management.**
-dontwarn java.awt.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn com.google.errorprone.annotations.**
