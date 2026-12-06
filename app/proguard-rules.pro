# Strip verbose/debug/info logs in release builds so post titles and comments are never logged.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Keep Kotlinx Serialization & Room models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.dccon.aihelper.model.**$$serializer { *; }
-keepclassmembers class com.dccon.aihelper.model.** {
    *** Companion;
}

# Keep LiteRT-LM JNI bindings
-keep class com.google.ai.edge.litertlm.** { *; }
