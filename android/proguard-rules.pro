-allowaccessmodification
-keepclasseswithmembers class app.absentmotion.** {
    native <methods>;
}
# shared/cpp/tool_jni.c and py_bridge.c resolve these members by name.
-keep class app.absentmotion.tools.custom.ToolJsHost { *; }
-keepclassmembers class app.absentmotion.tools.PyEngine {
    *** call(...);
}
-dontwarn androidx.window.extensions.**
-dontwarn androidx.window.sidecar.**
