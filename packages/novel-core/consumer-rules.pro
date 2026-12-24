# Keep kotlinx.serialization DTOs used by :packages:novel-core
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class com.readmaxing.core.api.** {
    *** Companion;
}
-keepclasseswithmembers class com.readmaxing.core.api.** {
    kotlinx.serialization.KSerializer serializer(...);
}
