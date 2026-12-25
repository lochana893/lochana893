-keep class com.yausername.** { *; }
# Both create their classes by reflection; without these the app crashes on the first YouTube link.
-keep class org.apache.commons.compress.archivers.zip.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keepattributes Signature,*Annotation*
# Desktop-only parts of the YouTube library's dependencies.
-dontwarn java.beans.**
-dontwarn org.w3c.dom.bootstrap.**
-dontwarn org.tukaani.xz.**
