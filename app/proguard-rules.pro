-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class kotlinx.serialization.** { *; }
-keepclassmembers class com.hmy0901.yuadl.**$$serializer { *; }
-keepclassmembers class com.hmy0901.yuadl.** {
    *** Companion;
}
-keep class com.hmy0901.yuadl.core.model.** { *; }
-keep class com.hmy0901.yuadl.core.updater.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
