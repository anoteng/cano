# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class no.noteng.cano.** {
    *** Companion;
}
-keepclasseswithmembers class no.noteng.cano.** {
    kotlinx.serialization.KSerializer serializer(...);
}
