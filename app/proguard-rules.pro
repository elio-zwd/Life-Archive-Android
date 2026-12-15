# ONNX Runtime 的 JNI 按名称查找 Java 类型和方法。
-keep class ai.onnxruntime.** { *; }

# WebView 通过 JavaScript 字符串调用桥接方法。
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
