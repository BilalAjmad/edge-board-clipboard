# Keep @Keep classes and Firestore model classes for release R8/ProGuard builds
-keepclassmembers class * {
    @androidx.annotation.Keep <methods>;
}
-keep @androidx.annotation.Keep class * { *; }

# Keep Room entities & DAOs
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }

# Keep AdMob ad trampoline host activity, SDK callbacks & Mediation AdMobAdapter
-keep class com.example.ads.AdHostActivity { *; }
-keep class com.google.android.gms.ads.** { *; }
-keep class com.google.ads.mediation.** { *; }

# Retain generics, annotations, source file & line numbers
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
