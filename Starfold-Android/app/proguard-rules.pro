-keepattributes *Annotation*, InnerClasses, SourceFile, LineNumberTable
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.sorrowrain.starfold.**$$serializer { *; }
-keep class dev.sorrowrain.starfold.models.LXNSUtageNotesSerializer { *; }
-keepclassmembers class dev.sorrowrain.starfold.** {
    *** Companion;
}
-keepclasseswithmembers class dev.sorrowrain.starfold.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers enum dev.sorrowrain.starfold.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
