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
