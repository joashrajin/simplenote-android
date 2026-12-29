# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in /Users/dan/Documents/AndroidSDK/tools/proguard/proguard-android.txt
# You can edit the include path and order by changing the proguardFiles
# directive in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Add any project specific keep options here:

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# okhttp rules from https://github.com/square/okhttp/blob/master/okhttp/src/main/resources/META-INF/proguard/okhttp3.pro
# JSR 305 annotations are for embedding nullability information.
-dontwarn javax.annotation.**

# Error Prone annotations reference compiler-only JDK model types.
-dontwarn javax.lang.model.element.Modifier

# A resource is loaded with a relative path so the package of this class must be preserved.
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Animal Sniffer compileOnly dependency to ensure APIs are compatible with older versions of Java.
-dontwarn org.codehaus.mojo.animal_sniffer.*

# OkHttp platform used only on JVM and when Conscrypt dependency is available.
-dontwarn okhttp3.internal.platform.ConscryptPlatform

# AndroidAsync lib compiles these classes
-dontwarn org.bouncycastle.**

# Widget PendingIntents carry Stat values as Serializable extras, and the launcher keeps those
# intents across app updates. Serialization records the class name, so an obfuscated name that
# changes between releases would make a pre-update widget tap fail to deserialize the extra.
-keepnames class com.automattic.simplenote.analytics.AnalyticsTracker$Stat

# RevisionRequests replaces this list by its name. Without it, loading a note's history twice at once can close the app.
-keepclassmembers class com.simperium.client.Channel {
    java.util.List revisionCollectors;
}

# BackgroundWrites stores the answer to a refused change under the lock that changes are applied under. It finds the
# lock by these names, and without it an answer can replace newer text.
-keepclassmembers class com.simperium.client.Channel {
    com.simperium.client.Channel$ChangeProcessor mChangeProcessor;
}
-keepclassmembers class com.simperium.client.Channel$ChangeProcessor {
    java.lang.Object mLock;
}

# Room instantiates WorkDatabase_Impl reflectively via its no-arg constructor at WorkManager
# startup. Under AGP 9 strict full mode, Room 2.6's consumer rule (`-keep class * extends
# androidx.room.RoomDatabase`) no longer implies `<init>()`.
-keep class androidx.work.impl.WorkDatabase_Impl {
    <init>();
}
