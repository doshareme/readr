-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class labs.dx.tts.engine.NativeTtsChunkCallback { *; }
-keep class labs.dx.tts.engine.PhononTTS$** { *; }
-keep class labs.dx.tts.engine.PhononTTS { *; }

# JNA (Phonon runtime): native code binds Library interfaces, Structures and Callbacks by reflection.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.Library { *; }
-keep class * extends com.sun.jna.Structure { *; }
-keep class * implements com.sun.jna.Callback { *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**
