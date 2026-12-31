# Keep kotlinx.serialization generated serializers
-keepclassmembers class org.cloudreve.android.api.** {
    *** Companion;
}
-keepclasseswithmembers class org.cloudreve.android.api.** {
    kotlinx.serialization.KSerializer serializer*(...);
}
# Room database implementations are constructed reflectively by Room and
# WorkManager; R8 (AGP 9) strips the generated no-arg constructor otherwise.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-dontwarn okhttp3.**
-dontwarn okio.**
