# ===== 安全裁剪规则（保守版）=====
# 目标：只裁剪依赖库中的死代码，完整保留播放器与业务代码，避免裁剪导致播放/登录失效。

# Media3 / ExoPlayer：播放核心（TS/HLS 解码、Renderer、DataSource）全部保留
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# 业务代码全部保留（登录/签名/云台/播放地址解析等）
-keep class com.example.aijia.** { *; }

# 保留注解、泛型签名、内部类等结构信息
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes InnerClasses
-keepattributes EnclosingMethod
-keepattributes SourceFile,LineNumberTable

# 抑制依赖库的可选依赖告警
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.**
