# Keep @Keep classes and Firestore model classes for release R8/ProGuard builds
-keepclassmembers class * {
    @androidx.annotation.Keep <methods>;
}
-keep @androidx.annotation.Keep class * { *; }

# Keep Room entities & DAOs
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }

# Keep AdMob ad trampoline host activity
-keep class com.example.ads.AdHostActivity { *; }

# Retain source file & line numbers for crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
