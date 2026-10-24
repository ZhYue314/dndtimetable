# Keep Shizuku API classes (used via reflection/binder)
-keep class dev.rikka.shizuku.api.** { *; }
-keep class moe.shizuku.api.** { *; }
-dontwarn dev.rikka.shizuku.**
-dontwarn moe.shizuku.**

# Keep the reflection-touched IAudioService method calls
-keepattributes *Annotation*
-dontwarn android.media.IAudioService

# 学习通作业页通过 window.DndBridge 调用原生选图（@JavascriptInterface 反射调用，类名/方法名不能被裁/改）
-keep class com.dndtimetable.ui.DndJsBridge { *; }
