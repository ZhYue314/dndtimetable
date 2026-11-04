# 只保留必须通过反射/JS 调用的符号；其余交给 R8 裁剪。
# 学习通作业页通过 window.DndBridge 调用原生选图/退出等能力（@JavascriptInterface 反射调用，类名/方法名不能被裁/改）
-keep class com.dndtimetable.ui.DndJsBridge { *; }

# 崩溃栈可读：保留源文件名与行号（发布时同时归档 mapping.txt）
-keepattributes SourceFile,LineNumberTable
