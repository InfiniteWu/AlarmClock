# Keep kotlinx.serialization generated serializers.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class top.jorinedu.alarmclock.**$$serializer { *; }
-keepclassmembers class top.jorinedu.alarmclock.** {
    *** Companion;
}
-keepclasseswithmembers class top.jorinedu.alarmclock.** {
    kotlinx.serialization.KSerializer serializer(...);
}
