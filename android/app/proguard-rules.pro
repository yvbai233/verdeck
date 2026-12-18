# Keep JNI class & native methods intact
-keepclasseswithmembernames,includedescriptorclasses class io.verdeck.app.core.VerDeckEngine {
    native <methods>;
}
-keep class io.verdeck.app.core.VerDeckEngine { *; }

# Keep kotlinx.serialization serializers and models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keep class io.verdeck.app.core.** { *; }
-keep,includedescriptorclasses class io.verdeck.app.core.**$$serializer { *; }
-keepclassmembers class io.verdeck.app.core.** {
    *** Companion;
}
-keepclasseswithmembers class io.verdeck.app.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}
