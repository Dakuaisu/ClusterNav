# Keep Valhalla JNI and Moshi/OpenAPI models
-keep class com.valhalla.** { *; }
-keep class io.github.rallista.** { *; }
-keep class com.squareup.moshi.** { *; }

# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.clusternav.**$$serializer { *; }
-keepclassmembers class com.clusternav.** {
    *** Companion;
}
-keepclasseswithmembers class com.clusternav.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# MapLibre native bridge
-keep class org.maplibre.android.** { *; }
-dontwarn org.maplibre.android.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
