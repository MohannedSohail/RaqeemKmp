# Preserve JNI native method names and enclosing classes (Sherpa-ONNX + SQLCipher)
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Preserve Sherpa-ONNX JNI classes and native methods
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Preserve SQLCipher JNI callback classes and fields
-keep class net.zetetic.database.sqlcipher.** { *; }

# Strip android.util.Log calls in release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
}

# Strip Kotlin println/print calls in release builds
-assumenosideeffects class kotlin.io.ConsoleKt {
    public static void println(...);
    public static void print(...);
}
