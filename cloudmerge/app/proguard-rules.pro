# kotlinx.serialization: keep generated serializers of our models.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.moni.cloudmerge.** {
    *** Companion;
}
-keepclasseswithmembers class com.moni.cloudmerge.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.moni.cloudmerge.**$$serializer { *; }
# Strip verbose/debug logging from release builds (defence in depth: we never log tokens anyway).
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
