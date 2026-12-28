# Keep CameraX & Compose models safe under R8
-keep class com.klein.pocketscanner.model.** { *; }
-dontwarn androidx.camera.**

# Keep OpenCV 4.10 JNI & Java wrapper classes intact under R8 minification
-keep class org.opencv.** { *; }
-keepclasseswithmembernames class org.opencv.** {
    native <methods>;
}
