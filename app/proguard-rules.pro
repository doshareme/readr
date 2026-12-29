# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# LiteRT-LM (Ask's on-device model): its JNI library calls back into these classes and
# converts messages with Gson; the AAR ships no keep rules of its own.
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.gson.** { *; }
-dontwarn com.google.ai.edge.litertlm.**

# R8 full mode does not keep no-arg constructors for "-keep class" rules. ML Kit /
# Firebase component discovery instantiates registrars reflectively from manifest
# meta-data; without <init>() every registrar is skipped and
# TextRecognition.getClient() NPEs (1.1.0 internal-testing start-up crash).
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
# Other reflectively-instantiated classes whose constructors R8 removed.
-keep class org.tensorflow.lite.InterpreterFactoryImpl { <init>(); }
-keep class * extends androidx.work.InputMerger { <init>(); }
