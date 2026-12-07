-allowaccessmodification
-keepclasseswithmembers class app.absentmotion.** {
    native <methods>;
}
-keep class app.absentmotion.tools.custom.ToolJsHost { *; }
-keepclassmembers class app.absentmotion.tools.PyEngine { *** call(...); }
-dontwarn androidx.window.extensions.**
-dontwarn androidx.window.sidecar.**
