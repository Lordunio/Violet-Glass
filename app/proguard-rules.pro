# Preserve useful line numbers for local crash diagnosis with the archived R8 mapping.
# Room and AndroidX supply their consumer rules; no blanket keep of the application.
-keepattributes SourceFile,LineNumberTable

-keep class com.example.microfeatures.** { *; }
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
# JNA also ships desktop AWT helpers that are unused by Vosk on Android.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
