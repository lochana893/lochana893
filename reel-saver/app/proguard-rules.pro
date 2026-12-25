-keep class com.yausername.** { *; }
-keepattributes Signature,*Annotation*
# Desktop-only parts of the YouTube library's dependencies.
-dontwarn java.beans.**
-dontwarn org.w3c.dom.bootstrap.**
-dontwarn org.tukaani.xz.**
