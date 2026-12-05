# LiteRT-LM: JNI and reflection (tool calling, JSON conversion) need the public API intact.
-keep class com.google.ai.edge.litertlm.** { *; }
-keepclassmembers class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**
# Gson (pulled in by LiteRT-LM)
-keepattributes Signature, *Annotation*
-dontwarn sun.misc.**
# kotlinx.serialization
-keepclassmembers @kotlinx.serialization.Serializable class ** { *** Companion; *; }
