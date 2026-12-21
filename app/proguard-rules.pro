# Keep @Keep classes and model classes for release R8/ProGuard builds
-keepclassmembers class * {
    @androidx.annotation.Keep <methods>;
}
-keep @androidx.annotation.Keep class * { *; }

# Keep Room entities & DAOs
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }

# Keep ad trampoline host activity & Start.io SDK classes
-keep class com.example.ads.AdHostActivity { *; }
-keep class com.startapp.** { *; }
-keepclassmembers class com.startapp.** {
    <init>(...);
    <fields>;
    <methods>;
}
-keep class com.truenet.** { *; }
-keep class com.google.android.gms.ads.identifier.** { *; }
-keep class com.google.android.play.core.** { *; }
-dontwarn android.webkit.JavascriptInterface
-dontwarn com.startapp.**
-dontwarn com.google.android.gms.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.jetbrains.annotations.**

# Retain generics, annotations, source file & line numbers
-keepattributes Exceptions,Signature,InnerClasses,Deprecated,EnclosingMethod,*Annotation*,JavascriptInterface
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Strip all runtime Log calls in release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
}

